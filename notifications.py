"""Real-time Android phone push notifications (via ntfy.sh) and
Android bank/Google Wallet notification webhook parser (MacroDroid / Tasker).
"""

import re
from typing import Any, Dict, Optional, Tuple
import urllib.error
import urllib.request

from db import FinanceDB, infer_category


# Regex patterns for parsing Android bank / Google Wallet notifications
AMOUNT_RE = re.compile(r"\$\s*([0-9]{1,3}(?:,[0-9]{3})*(?:\.[0-9]{1,2})?|[0-9]+(?:\.[0-9]{1,2})?)")
MERCHANT_PATTERNS = [
    re.compile(r"\bat\s+([A-Za-z0-9&'.,#* -]{2,45}?)(?:\s+(?:with|on|using|from|for|ending|was|has)\b|[.!\n]|$)", re.IGNORECASE),
    re.compile(r"\bto\s+([A-Za-z0-9&'.,#* -]{2,45}?)(?:\s+(?:with|on|using|from|for|ending|was)\b|[.!\n]|$)", re.IGNORECASE),
    re.compile(r"\bfrom\s+([A-Za-z0-9&'.,#* -]{2,45}?)(?:\s+(?:with|on|using|for|ending|was)\b|[.!\n]|$)", re.IGNORECASE),
]


def parse_android_notification(raw_text: str) -> Dict[str, Any]:
    """Extract purchase amount, merchant, and auto-category from an Android notification string."""
    text = (raw_text or "").strip()
    amt_match = AMOUNT_RE.search(text)
    if not amt_match:
        raise ValueError("Could not find a dollar amount (e.g., $18.45) in the notification text.")

    amount = float(amt_match.group(1).replace(",", ""))
    merchant = "Card Purchase"
    for pat in MERCHANT_PATTERNS:
        m = pat.search(text)
        if m:
            candidate = m.group(1).strip(" -:,.#*")
            if len(candidate) >= 2:
                merchant = candidate
                break

    category = infer_category(merchant + " " + text)
    return {
        "amount": round(amount, 2),
        "merchant": merchant,
        "category": category,
        "notes": f"Captured from Android notification: {text[:180]}",
    }


def send_ntfy_push(
    server_url: str,
    topic: str,
    title: str,
    message: str,
    priority: str = "default",
    tags: str = "money_with_wings",
    timeout: float = 6.0,
) -> Tuple[bool, str]:
    """Send a push notification to an Android phone subscribed to an ntfy topic."""
    clean_server = (server_url or "https://ntfy.sh").rstrip("/")
    clean_topic = (topic or "").strip().lstrip("/")
    if not clean_topic:
        return False, "No ntfy topic configured."

    url = f"{clean_server}/{clean_topic}"
    headers = {
        "Title": title[:120].encode("ascii", "ignore").decode("ascii") or "BudgetPilot Alert",
        "Priority": priority if priority in ("min", "low", "default", "high", "urgent") else "default",
        "Tags": tags,
        "Content-Type": "text/plain; charset=utf-8",
    }
    req = urllib.request.Request(url, data=message.encode("utf-8"), headers=headers, method="POST")
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            if 200 <= resp.status < 300:
                return True, ""
            return False, f"HTTP {resp.status}"
    except urllib.error.URLError as exc:
        return False, f"Network error: {exc.reason}"
    except Exception as exc:
        return False, str(exc)


def dispatch_purchase_alert(
    db: FinanceDB,
    tx: Dict[str, Any],
    analytics: Dict[str, Any],
) -> Dict[str, Any]:
    """Build a real-time budget-aware purchase alert, log it locally, and push via ntfy if enabled."""
    settings = db.get_settings()
    cat = tx.get("category", "Other")
    amt = float(tx.get("amount") or 0.0)
    merchant = tx.get("merchant", "Purchase")

    cat_info: Optional[Dict[str, Any]] = None
    for c in analytics.get("category_forecasts", []):
        if c["category"] == cat:
            cat_info = c
            break

    safe_daily = float(analytics.get("summary", {}).get("daily_safe_to_spend") or 0.0)
    today_spend = float(analytics.get("summary", {}).get("today_spend") or 0.0)

    priority = "default"
    tags = "credit_card"
    status_line = f"Daily safe-to-spend left: ${safe_daily:,.2f}/day (Today total: ${today_spend:,.2f})"

    if cat_info and cat_info["budget_limit"] > 0:
        mtd = cat_info["actual_mtd"]
        limit = cat_info["budget_limit"]
        proj = cat_info["projected_eom"]
        pct = cat_info["pct_used"]
        if mtd > limit:
            priority = "urgent"
            tags = "rotating_light,warning"
            budget_line = f"{cat}: ${mtd:,.2f} / ${limit:,.0f} ({pct:.0f}% — OVER BUDGET by ${mtd - limit:,.2f}!)"
        elif proj > limit * 1.12 or pct >= 80:
            priority = "high"
            tags = "warning,chart_with_upwards_trend"
            budget_line = f"{cat}: ${mtd:,.2f} / ${limit:,.0f} ({pct:.0f}% used; regression projects ${proj:,.0f} by month-end)"
        else:
            budget_line = f"{cat}: ${mtd:,.2f} / ${limit:,.0f} ({pct:.0f}% used — on track)"
    else:
        budget_line = f"Category: {cat} (no monthly cap set)"

    title = f"Spent ${amt:,.2f} at {merchant}"
    body = f"{budget_line}\n{status_line}"

    ntfy_enabled = settings.get("ntfy_enabled") == "1"
    alert_mode = settings.get("ntfy_alert_mode", "every_purchase")
    should_push = ntfy_enabled and (
        alert_mode == "every_purchase" or priority in ("high", "urgent")
    )

    if should_push:
        ok, err = send_ntfy_push(
            settings.get("ntfy_server", "https://ntfy.sh"),
            settings.get("ntfy_topic", ""),
            title=title,
            message=body,
            priority=priority,
            tags=tags,
        )
        log = db.log_notification(
            channel="ntfy_android",
            title=title,
            message=body,
            priority=priority,
            status="sent" if ok else "failed",
            error=err,
        )
    else:
        reason = "ntfy push disabled (logged locally)" if not ntfy_enabled else f"Skipped push (mode={alert_mode}, priority={priority})"
        log = db.log_notification(
            channel="in_app",
            title=title,
            message=body,
            priority=priority,
            status="logged",
            error=reason,
        )

    return log
