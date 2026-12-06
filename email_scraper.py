"""IMAP Email Alert Scraper for Credit Card & Bank Alerts (Chase, Amex, Capital One, etc.).

Zero external dependencies: uses Python's built-in imaplib and email modules.
Parses both:
  1. Purchase / transaction alert emails -> adds to transactions + triggers regression & Android push
  2. Daily balance alert emails -> reports & optionally updates matching debt account balances
"""

from datetime import date, datetime, timedelta
import email
from email.header import decode_header
from email.utils import parsedate_to_datetime
import html
import imaplib
import re
from typing import Any, Dict, List, Optional, Tuple

from db import FinanceDB, infer_category


AMOUNT_RE = re.compile(
    r"\$\s*([0-9]{1,3}(?:,[0-9]{3})*(?:\.[0-9]{2})|[0-9]+(?:\.[0-9]{2}))"
)
CARD_LAST4_RE = re.compile(
    r"(?:ending\s+in|ending|acct\s*#?|account\s+ending\s+in|card\s+ending\s+in|\.\.\.|x{2,4})\s*(\d{4})\b",
    re.IGNORECASE,
)

PURCHASE_PATTERNS = (
    re.compile(r"\byou\s+made\s+a\s+\$", re.IGNORECASE),
    re.compile(r"\b(?:purchase|charge|transaction|debit)\s+(?:of|for)\s+\$", re.IGNORECASE),
    re.compile(r"\b\$\s*[0-9,.]+\s+(?:transaction|purchase|charge|debit)\s+(?:with|at)\b", re.IGNORECASE),
    re.compile(r"\b(?:spent|charged|paid)\s+\$", re.IGNORECASE),
    re.compile(r"\bwas\s+authorized\b", re.IGNORECASE),
)

BALANCE_KEYWORDS = (
    "daily balance",
    "current balance",
    "account balance",
    "statement balance",
    "statement is ready",
    "statement ready",
    "balance is $",
    "balance is ",
    "your balance",
    "balance as of",
    "credit card balance",
    "payment due",
    "minimum payment",
    "available credit",
    "credit limit",
    "account summary",
)

NON_PURCHASE_KEYWORDS = (
    "payment received",
    "payment posted",
    "thank you for your payment",
    "autopay",
    "direct deposit",
    "refund",
    "credit of $",
    "transfer",
    "wire ",
    "withdrawal",
)

MERCHANT_RES = [
    re.compile(
        r"\b(?:with|at)\s+([A-Z0-9][A-Za-z0-9&'.,#* / -]{1,50}?)(?:\s+(?:on|for|using|with|ending|has|was|is|in)\b|[.\n\r]|$)",
        re.IGNORECASE,
    ),
    re.compile(
        r"\bMerchant\s*:\s*([A-Za-z0-9&'.,#* / -]{2,50}?)(?:[\n\r|]|$)",
        re.IGNORECASE,
    ),
    re.compile(
        r"\bWhere\s*:\s*([A-Za-z0-9&'.,#* / -]{2,50}?)(?:[\n\r|]|$)",
        re.IGNORECASE,
    ),
]


def _decode_mime_header(value: str) -> str:
    if not value:
        return ""
    parts = []
    for chunk, encoding in decode_header(value):
        if isinstance(chunk, bytes):
            parts.append(chunk.decode(encoding or "utf-8", errors="replace"))
        else:
            parts.append(str(chunk))
    return "".join(parts).strip()


def _strip_html(raw: str) -> str:
    text = re.sub(r"(?is)<(script|style).*?>.*?</\1>", " ", raw)
    text = re.sub(r"(?s)<[^>]+>", " ", text)
    text = html.unescape(text)
    return re.sub(r"\s+", " ", text).strip()


def _extract_email_body(msg: email.message.Message) -> str:
    plain_parts: List[str] = []
    html_parts: List[str] = []
    if msg.is_multipart():
        for part in msg.walk():
            ctype = (part.get_content_type() or "").lower()
            disp = str(part.get("Content-Disposition") or "").lower()
            if "attachment" in disp:
                continue
            payload = part.get_payload(decode=True)
            if not payload:
                continue
            charset = part.get_content_charset() or "utf-8"
            decoded = payload.decode(charset, errors="replace")
            if ctype == "text/plain":
                plain_parts.append(decoded)
            elif ctype == "text/html":
                html_parts.append(decoded)
    else:
        payload = msg.get_payload(decode=True)
        if payload:
            charset = msg.get_content_charset() or "utf-8"
            decoded = payload.decode(charset, errors="replace")
            if (msg.get_content_type() or "").lower() == "text/html":
                html_parts.append(decoded)
            else:
                plain_parts.append(decoded)

    if plain_parts:
        return re.sub(r"\s+", " ", "\n".join(plain_parts)).strip()
    if html_parts:
        return _strip_html("\n".join(html_parts))
    return ""


def parse_card_alert_email(
    subject: str,
    body: str,
    sender: str = "",
    email_date: Optional[str] = None,
) -> Optional[Dict[str, Any]]:
    """Parse a credit card / bank alert email into either a transaction or balance update."""
    subj = (subject or "").strip()
    txt = (body or "").strip()
    combined = f"{subj}\n{txt}"
    lower = combined.lower()

    amt_match = AMOUNT_RE.search(combined)
    if not amt_match:
        return None
    amount = round(float(amt_match.group(1).replace(",", "")), 2)
    if amount <= 0:
        return None

    last4_match = CARD_LAST4_RE.search(combined)
    card_last4 = last4_match.group(1) if last4_match else ""
    tx_date = (email_date or date.today().isoformat())[:10]

    subj_lower = subj.lower()
    is_balance_subject = any(kw in subj_lower for kw in BALANCE_KEYWORDS) or "balance" in subj_lower
    is_balance_body = any(kw in lower for kw in BALANCE_KEYWORDS)
    is_non_purchase = any(kw in lower for kw in NON_PURCHASE_KEYWORDS)
    is_explicit_purchase = any(pat.search(combined) for pat in PURCHASE_PATTERNS)

    # 1. Daily balance / statement emails NEVER count as spending
    if is_balance_subject or is_balance_body:
        return {
            "kind": "balance",
            "date": tx_date,
            "balance": amount,
            "card_last4": card_last4,
            "sender": sender,
            "subject": subj[:140],
        }

    if is_non_purchase:
        return None

    # 2. Explicit purchase / swipe alert emails map to spending transactions
    if is_explicit_purchase:
        merchant = "Card Purchase"
        for pat in MERCHANT_RES:
            m = pat.search(combined)
            if m:
                cand = m.group(1).strip(" -:,.#*")
                # Ignore generic non-merchant captures like "your Chase card"
                if len(cand) >= 2 and not cand.lower().startswith(("your ", "account", "card ")):
                    merchant = cand[:60]
                    break
        category = infer_category(f"{merchant} {subj}")
        return {
            "kind": "transaction",
            "date": tx_date,
            "merchant": merchant,
            "category": category,
            "amount": amount,
            "card_last4": card_last4,
            "notes": f"Email alert ({sender or 'bank'}): {subj[:120]}",
        }

    return None


def sync_imap_mailbox(
    db: FinanceDB,
    settings: Dict[str, str],
    dispatch_alert_fn=None,
    build_snapshot_fn=None,
) -> Dict[str, Any]:
    """Connect to user's IMAP mailbox, scrape new credit card alert emails, and persist them."""
    host = (settings.get("email_imap_host") or "imap.gmail.com").strip()
    port = int(settings.get("email_imap_port") or "993")
    username = (settings.get("email_username") or "").strip()
    password = (settings.get("email_password") or "").strip()
    folder = (settings.get("email_folder") or "INBOX").strip()
    lookback_days = max(1, min(30, int(settings.get("email_lookback_days") or "7")))
    sender_filters = [
        s.strip().lower()
        for s in (settings.get("email_sender_filter") or "chase,amex,americanexpress,capitalone,citi,discover,bankofamerica,wellsfargo,alerts").split(",")
        if s.strip()
    ]

    if not username or not password:
        return {
            "ok": False,
            "error": "Enter your email address and IMAP App Password in Settings first.",
            "checked": 0,
            "new_transactions": 0,
            "balance_updates": 0,
        }

    since_str = (date.today() - timedelta(days=lookback_days)).strftime("%d-%b-%Y")
    checked = 0
    new_txs: List[Dict[str, Any]] = []
    balance_updates: List[Dict[str, Any]] = []

    mail: Optional[imaplib.IMAP4_SSL] = None
    try:
        mail = imaplib.IMAP4_SSL(host, port, timeout=15)
        mail.login(username, password)
        status, _ = mail.select(folder, readonly=True)
        if status != "OK":
            return {
                "ok": False,
                "error": f"Could not open mailbox folder '{folder}'.",
                "checked": 0,
                "new_transactions": 0,
                "balance_updates": 0,
            }

        status, data = mail.search(None, f"(SINCE {since_str})")
        if status != "OK" or not data or not data[0]:
            return {
                "ok": True,
                "checked": 0,
                "new_transactions": 0,
                "balance_updates": 0,
                "message": "No recent emails found in lookback window.",
            }

        msg_ids = data[0].split()[-80:]  # cap to most recent 80 emails per sync
        for msg_id in msg_ids:
            checked += 1
            f_status, msg_data = mail.fetch(msg_id, "(RFC822)")
            if f_status != "OK" or not msg_data or not isinstance(msg_data[0], tuple):
                continue

            msg = email.message_from_bytes(msg_data[0][1])
            sender = _decode_mime_header(msg.get("From", ""))
            subject = _decode_mime_header(msg.get("Subject", ""))
            raw_mid = (msg.get("Message-ID") or f"{folder}:{msg_id.decode('ascii', 'ignore')}").strip()

            # Filter to bank/card alert emails
            haystack = f"{sender} {subject}".lower()
            if sender_filters and not any(tok in haystack for tok in sender_filters):
                continue

            if db.is_email_processed(raw_mid):
                continue

            # Parse date
            tx_date = date.today().isoformat()
            try:
                if msg.get("Date"):
                    tx_date = parsedate_to_datetime(msg.get("Date")).date().isoformat()
            except Exception:
                pass

            body = _extract_email_body(msg)
            parsed = parse_card_alert_email(subject, body, sender=sender, email_date=tx_date)
            if not parsed:
                continue

            if parsed["kind"] == "transaction":
                # Skip if Plaid or another live alert already recorded this exact amount within ±3 days
                if db.has_similar_transaction(parsed["date"], parsed["amount"], window_days=3):
                    db.mark_email_processed(
                        raw_mid,
                        subject=subject[:180],
                        sender=sender[:120],
                        kind="dedup_skipped",
                        parsed_summary=f"Already tracked ${parsed['amount']:.2f} at {parsed['merchant']}",
                    )
                    continue
                tx = db.add_transaction(
                    {
                        "date": parsed["date"],
                        "merchant": parsed["merchant"],
                        "category": parsed["category"],
                        "amount": parsed["amount"],
                        "tx_type": "expense",
                        "source": "email_alert",
                        "notes": parsed["notes"],
                    }
                )
                db.mark_email_processed(
                    raw_mid,
                    subject=subject[:180],
                    sender=sender[:120],
                    kind="transaction",
                    parsed_summary=f"${parsed['amount']:.2f} at {parsed['merchant']} ({parsed['category']})",
                )
                new_txs.append(tx)
                if dispatch_alert_fn and build_snapshot_fn:
                    snap = build_snapshot_fn()
                    dispatch_alert_fn(db, tx, snap["analytics"])

            elif parsed["kind"] == "balance":
                # If a debt account name contains the card's last 4 digits, auto-update its balance!
                matched_debt = None
                if parsed["card_last4"]:
                    for d in db.list_debts():
                        if parsed["card_last4"] in d["name"]:
                            matched_debt = db.update_debt(d["id"], {"balance": parsed["balance"]})
                            break
                db.mark_email_processed(
                    raw_mid,
                    subject=subject[:180],
                    sender=sender[:120],
                    kind="balance",
                    parsed_summary=f"Balance ${parsed['balance']:.2f} (card {parsed['card_last4'] or 'N/A'})",
                )
                balance_updates.append(
                    {
                        "balance": parsed["balance"],
                        "card_last4": parsed["card_last4"],
                        "updated_debt": matched_debt["name"] if matched_debt else None,
                    }
                )

        return {
            "ok": True,
            "checked": checked,
            "new_transactions": len(new_txs),
            "balance_updates": len(balance_updates),
            "transactions": new_txs,
            "balances": balance_updates,
        }
    except imaplib.IMAP4.error as exc:
        return {
            "ok": False,
            "error": f"IMAP login/server error: {exc}. (For Gmail/iCloud, make sure you use an App Password, not your regular password.)",
            "checked": checked,
            "new_transactions": len(new_txs),
            "balance_updates": len(balance_updates),
        }
    except Exception as exc:
        return {
            "ok": False,
            "error": f"Email sync failed: {exc}",
            "checked": checked,
            "new_transactions": len(new_txs),
            "balance_updates": len(balance_updates),
        }
    finally:
        if mail is not None:
            try:
                mail.logout()
            except Exception:
                pass
