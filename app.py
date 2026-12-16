#!/usr/bin/env python3
"""BudgetPilot — Local-First Personal Finance, Debt Optimizer, Real-Time Regression,
Gemini AI Coach (Chat + Speech), and Android Real-Time Alert Web App.

Zero external dependencies: runs on standard Python 3.9+ and SQLite.
"""

import argparse
import base64
import csv
from datetime import date, datetime, timedelta
from http import HTTPStatus
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
import hmac
import io
import ipaddress
import json
import mimetypes
import os
import re
import secrets
import socket
import threading
import time
from typing import Any, Dict, List, Optional, Tuple
from urllib.parse import parse_qs, urlparse
import uuid

from analytics import run_spending_analytics
from coach_agent import (
    cancel_all_pending_actions,
    cancel_pending_action,
    confirm_all_pending_actions,
    execute_confirmed_action,
    run_coach_agent,
)
from db import DEFAULT_DB_PATH, FinanceDB, infer_category
from email_scraper import parse_card_alert_email, sync_imap_mailbox
from finance_engine import (
    US_STATES,
    calculate_paycheck,
    calculate_rent_affordability,
    compare_debt_strategies,
)
from forecast_engine import run_financial_forecast
from gemini_client import chat_with_coach, generate_daily_summary, list_available_gemini_models
from notifications import dispatch_purchase_alert, parse_android_notification, send_ntfy_push
from plaid_sync import (
    complete_hosted_link,
    connect_sandbox_instant,
    create_hosted_link,
    sync_plaid_to_server_db,
)
from weekly_reports import generate_weekly_spending_report


BASE_DIR = os.path.dirname(os.path.abspath(__file__))
STATIC_DIR = os.path.join(BASE_DIR, "static")
ATTACHMENTS_DIR = os.path.join(BASE_DIR, "attachments")
OTA_DIR = os.path.join(BASE_DIR, "ota")


def _read_ota_metadata() -> Optional[Dict[str, Any]]:
    meta_path = os.path.join(OTA_DIR, "latest.json")
    apk_path = os.path.join(OTA_DIR, "daikoku-latest.apk")
    if not os.path.isfile(meta_path) or not os.path.isfile(apk_path):
        return None
    try:
        with open(meta_path, "r", encoding="utf-8") as fh:
            meta = json.load(fh)
        if not isinstance(meta, dict):
            return None
        meta["size_bytes"] = os.path.getsize(apk_path)
        meta["download_path"] = "/api/ota/apk"
        meta["available"] = True
        return meta
    except Exception:
        return None


def _save_chat_attachments(raw_list: Any) -> Tuple[List[Dict[str, Any]], List[Dict[str, Any]]]:
    """Validate & save uploaded chat attachments (images, PDFs, text/CSV/code) with 0600 permissions.

    Returns (internal_attachments_for_agent, public_metadata_for_chat_ui).
    """
    if not isinstance(raw_list, list) or not raw_list:
        return [], []
    os.makedirs(ATTACHMENTS_DIR, mode=0o700, exist_ok=True)
    try:
        os.chmod(ATTACHMENTS_DIR, 0o700)
    except OSError:
        pass

    internal: List[Dict[str, Any]] = []
    public: List[Dict[str, Any]] = []
    total_bytes = 0
    max_per_file = 12 * 1024 * 1024  # 12 MB
    max_total = 18 * 1024 * 1024     # 18 MB

    for item in raw_list[:6]:
        if not isinstance(item, dict):
            continue
        name = os.path.basename(str(item.get("name") or "file").strip())[:120] or "file"
        mime = str(item.get("mime_type") or "").strip().lower()
        b64_raw = str(item.get("data_base64") or "").strip()
        if not b64_raw:
            continue
        # Strip optional data: URL prefix if browser passed FileReader.readAsDataURL
        if b64_raw.startswith("data:") and "," in b64_raw:
            hdr, b64_raw = b64_raw.split(",", 1)
            if not mime and ";" in hdr:
                mime = hdr[5:].split(";", 1)[0].strip().lower()
        try:
            raw_bytes = base64.b64decode(b64_raw, validate=False)
        except Exception:
            continue
        if not raw_bytes or len(raw_bytes) > max_per_file:
            continue
        if total_bytes + len(raw_bytes) > max_total:
            continue
        total_bytes += len(raw_bytes)

        if not mime:
            guessed, _ = mimetypes.guess_type(name)
            mime = (guessed or "application/octet-stream").lower()
        if mime == "image/jpg":
            mime = "image/jpeg"

        ext = os.path.splitext(name.lower())[1]
        if not re.match(r"^\.[a-z0-9]{1,8}$", ext):
            ext = mimetypes.guess_extension(mime) or ""
            if not re.match(r"^\.[a-z0-9]{1,8}$", ext):
                ext = ""
        att_id = f"{uuid.uuid4().hex}{ext}"
        dst_path = os.path.join(ATTACHMENTS_DIR, att_id)
        with open(dst_path, "wb") as fh:
            fh.write(raw_bytes)
        try:
            os.chmod(dst_path, 0o600)
        except OSError:
            pass

        clean_b64 = base64.b64encode(raw_bytes).decode("ascii")
        meta = {
            "id": att_id,
            "name": name,
            "mime_type": mime,
            "size": len(raw_bytes),
            "url": f"/api/attachments/{att_id}",
        }
        public.append(meta)
        internal.append({**meta, "saved_path": dst_path, "data_base64": clean_b64})

    return internal, public

_AGENT_TYPING_LOCK = threading.Lock()
_ACTIVE_AGENT_RUNS = 0
_RECENT_CHAT_IDS: Dict[str, float] = {}
_RECENT_CHAT_TEXTS: Dict[str, float] = {}


def _is_duplicate_chat_request(client_msg_id: str, user_msg: str, db: FinanceDB) -> bool:
    """Prevent duplicate user chat messages from retries, failovers, or double-taps."""
    now = time.time()
    db_scope = str(getattr(db, "db_path", "default"))
    norm_text = " ".join(user_msg.split()).strip().lower()
    text_key = f"{db_scope}|{norm_text}"
    id_key = f"{db_scope}|{client_msg_id}" if client_msg_id else ""

    with _AGENT_TYPING_LOCK:
        # Prune entries older than 5 minutes
        for k in [k for k, ts in _RECENT_CHAT_IDS.items() if now - ts > 300.0]:
            _RECENT_CHAT_IDS.pop(k, None)
        for k in [k for k, ts in _RECENT_CHAT_TEXTS.items() if now - ts > 180.0]:
            _RECENT_CHAT_TEXTS.pop(k, None)

        if id_key and id_key in _RECENT_CHAT_IDS:
            return True

        # Guard against concurrent double-tap or retry of the exact same prompt
        last_text_ts = _RECENT_CHAT_TEXTS.get(text_key)
        if last_text_ts is not None:
            age = now - last_text_ts
            # Always block rapid double-tap (< 8s), or longer identical prompts within 120s
            if age < 8.0 or (len(norm_text) >= 16 and age < 120.0):
                return True

        if id_key:
            _RECENT_CHAT_IDS[id_key] = now
        _RECENT_CHAT_TEXTS[text_key] = now

    # Also check persisted chat history (survives server restarts)
    recent = db.list_chat_messages(limit=6)
    if recent:
        # Block identical unanswered prompt within 120s
        last_msg = recent[-1]
        if last_msg.get("role") == "user" and " ".join(str(last_msg.get("content") or "").split()).strip().lower() == norm_text:
            try:
                last_ts = datetime.fromisoformat(str(last_msg.get("created_at") or "").replace(" ", "T"))
                if abs((datetime.now() - last_ts).total_seconds()) < 120.0:
                    return True
            except Exception:
                pass
        # Block identical longer prompt even if assistant just replied (< 120s)
        if len(norm_text) >= 16:
            last_user = next((m for m in reversed(recent) if m.get("role") == "user"), None)
            if last_user and " ".join(str(last_user.get("content") or "").split()).strip().lower() == norm_text:
                try:
                    last_ts = datetime.fromisoformat(str(last_user.get("created_at") or "").replace(" ", "T"))
                    if abs((datetime.now() - last_ts).total_seconds()) < 120.0:
                        return True
                except Exception:
                    pass
    return False


def _set_agent_run_delta(delta: int, db: Optional[FinanceDB] = None) -> None:
    global _ACTIVE_AGENT_RUNS
    with _AGENT_TYPING_LOCK:
        _ACTIVE_AGENT_RUNS = max(0, _ACTIVE_AGENT_RUNS + delta)
    if db is not None:
        db.notify_change()


def _is_agent_typing() -> bool:
    with _AGENT_TYPING_LOCK:
        return _ACTIVE_AGENT_RUNS > 0


_TAILSCALE_V4 = ipaddress.ip_network("100.64.0.0/10")
_TAILSCALE_V6 = ipaddress.ip_network("fd7a:115c:a1e0::/48")


def _parse_client_ip(raw_ip: str):
    clean = (raw_ip or "").strip()
    if "%" in clean:
        clean = clean.split("%", 1)[0]
    try:
        addr = ipaddress.ip_address(clean)
        if isinstance(addr, ipaddress.IPv6Address) and addr.ipv4_mapped:
            return addr.ipv4_mapped
        return addr
    except ValueError:
        return None


def _is_loopback_ip(raw_ip: str) -> bool:
    addr = _parse_client_ip(raw_ip)
    return bool(addr and addr.is_loopback)


def _is_allowed_client_ip(raw_ip: str) -> bool:
    """Allow loopback + Tailscale CGNAT/ULA peers only (blocks untrusted Wi-Fi/LAN peers)."""
    addr = _parse_client_ip(raw_ip)
    if not addr:
        return False
    if addr.is_loopback:
        return True
    if isinstance(addr, ipaddress.IPv4Address) and addr in _TAILSCALE_V4:
        return True
    if isinstance(addr, ipaddress.IPv6Address) and addr in _TAILSCALE_V6:
        return True
    if os.environ.get("DAIKOKU_ALLOW_LAN") == "1" and addr.is_private:
        return True
    return False


def _is_allowed_origin(origin: str) -> bool:
    """Only allow same-machine localhost or Tailscale origins (prevents cross-site attacks)."""
    if not origin:
        return False
    try:
        u = urlparse(origin.strip())
    except Exception:
        return False
    if u.scheme not in ("http", "https"):
        return False
    host = (u.hostname or "").strip().lower()
    if not host:
        return False
    if host in ("localhost", "127.0.0.1", "::1"):
        return True
    if host.endswith(".ts.net"):
        return True
    return _is_allowed_client_ip(host)


_SNAPSHOT_CACHE_LOCK = threading.Lock()
_SNAPSHOT_CACHE: Dict[Tuple[str, int, int, str], Tuple[float, Dict[str, Any]]] = {}
_SNAPSHOT_TTL_SEC = 30.0


def load_dotenv(path: str) -> None:
    """Minimal .env loader (does not overwrite existing environment variables)."""
    if not os.path.isfile(path):
        return
    try:
        with open(path, "r", encoding="utf-8") as fh:
            for raw in fh:
                line = raw.strip()
                if not line or line.startswith("#") or "=" not in line:
                    continue
                k, v = line.split("=", 1)
                k = k.strip()
                v = v.strip().strip('"').strip("'")
                if k and k not in os.environ:
                    os.environ[k] = v
    except OSError:
        pass


def detect_lan_ip() -> str:
    """Best-effort detection of the Mac's local Wi-Fi IP for Android LAN testing."""
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.settimeout(0.5)
            s.connect(("8.8.8.8", 80))
            return s.getsockname()[0]
    except Exception:
        return "127.0.0.1"


def detect_tailscale_ip() -> str:
    """Best-effort detection of this Mac's 100.x Tailscale IPv4 address."""
    try:
        import subprocess
        for bin_path in ("/Applications/Tailscale.app/Contents/MacOS/Tailscale", "tailscale"):
            try:
                out = subprocess.check_output([bin_path, "ip", "-4"], text=True, timeout=1.5, stderr=subprocess.DEVNULL).strip()
                if out and out.startswith("100."):
                    return out.splitlines()[0].strip()
            except Exception:
                continue
        # Fallback: inspect ifconfig for CGNAT 100.64.0.0/10 Tailscale interface
        out = subprocess.check_output(["/sbin/ifconfig"], text=True, timeout=1.5, stderr=subprocess.DEVNULL)
        for m in re.finditer(r"\binet\s+(100\.\d{1,3}\.\d{1,3}\.\d{1,3})\b", out):
            cand = m.group(1)
            addr = _parse_client_ip(cand)
            if isinstance(addr, ipaddress.IPv4Address) and addr in _TAILSCALE_V4:
                return cand
    except Exception:
        pass
    return ""


def mask_settings(settings: Dict[str, str], include_token: bool = True) -> Dict[str, Any]:
    """Return settings safe for sending to the frontend (masks Gemini API key & email password)."""
    key = settings.get("gemini_api_key") or os.environ.get("GEMINI_API_KEY") or ""
    has_key = bool(key.strip())
    masked_key = f"••••{key[-4:]}" if len(key) >= 4 else ("••••" if has_key else "")
    email_pw = settings.get("email_password") or ""
    has_email_pw = bool(email_pw.strip())
    return {
        "gemini_api_key_masked": masked_key,
        "gemini_key_configured": has_key,
        "gemini_model": settings.get("gemini_model", "gemini-3.8-flash"),
        "gemini_thinking_level": settings.get("gemini_thinking_level", "AUTO"),
        "ntfy_enabled": settings.get("ntfy_enabled", "0") == "1",
        "ntfy_server": settings.get("ntfy_server", "https://ntfy.sh"),
        "ntfy_topic": settings.get("ntfy_topic", ""),
        "ntfy_alert_mode": settings.get("ntfy_alert_mode", "every_purchase"),
        "daily_summary_enabled": settings.get("daily_summary_enabled", "1") == "1",
        "daily_summary_time": settings.get("daily_summary_time", "20:00"),
        "webhook_token": settings.get("webhook_token", "") if include_token else "",
        "email_enabled": settings.get("email_enabled", "0") == "1",
        "email_imap_host": settings.get("email_imap_host", "imap.gmail.com"),
        "email_imap_port": settings.get("email_imap_port", "993"),
        "email_username": settings.get("email_username", ""),
        "email_password_masked": "••••••••" if has_email_pw else "",
        "email_password_configured": has_email_pw,
        "email_folder": settings.get("email_folder", "INBOX"),
        "email_poll_minutes": settings.get("email_poll_minutes", "5"),
        "email_lookback_days": settings.get("email_lookback_days", "7"),
        "email_sender_filter": settings.get(
            "email_sender_filter",
            "chase,americanexpress,amex,capitalone,bankofamerica,citi,discover,wellsfargo,alerts",
        ),
    }


def build_full_snapshot(db: FinanceDB, server_port: int = 8765) -> Dict[str, Any]:
    """Compute the complete live dashboard state from SQLite (memoized by DB change generation)."""
    cache_key = (str(db.db_path), int(server_port), db.change_generation(), date.today().isoformat())
    now = time.time()
    with _SNAPSHOT_CACHE_LOCK:
        cached = _SNAPSHOT_CACHE.get(cache_key)
        if cached and (now - cached[0]) < _SNAPSHOT_TTL_SEC:
            return dict(cached[1])

    profile = db.get_profile()
    debts = db.list_debts()
    budgets = db.list_budgets()
    transactions = db.list_transactions(limit=600)
    settings = db.get_settings()

    paycheck = calculate_paycheck(profile)
    extra_debt = max(0.0, float(profile.get("extra_debt_payment") or 0.0))
    debt_comparison = compare_debt_strategies(debts, extra_monthly=extra_debt)

    discretionary_budget = sum(
        float(b["monthly_limit"]) for b in budgets if b.get("kind") == "discretionary"
    )
    rent = calculate_rent_affordability(
        paycheck=paycheck,
        debts=debts,
        candidate_rent=float(profile.get("candidate_rent") or 0.0),
        utilities_monthly=float(profile.get("utilities_monthly") or 175.0),
        non_rent_essentials=float(profile.get("non_rent_essentials") or 750.0),
        discretionary_budget=discretionary_budget or 450.0,
    )
    analytics = run_spending_analytics(
        transactions=transactions,
        budgets=budgets,
        debts=debts,
        paycheck=paycheck,
        profile=profile,
    )

    payoff_plan = None
    try:
        raw_plan = settings.get("payoff_plan_json") or ""
        if raw_plan.strip():
            payoff_plan = json.loads(raw_plan)
    except Exception:
        payoff_plan = None

    result = {
        "profile": profile,
        "paycheck": paycheck,
        "rent": rent,
        "debts": debts,
        "debt_payments": db.list_debt_payments(limit=30),
        "pending_debt_payments": db.list_debt_payments(limit=20, status="pending"),
        "investments": db.list_investments(),
        "payoff_plan": payoff_plan,
        "plaid_items": [
            {
                "id": i["id"],
                "institution_name": i["institution_name"],
                "item_type": i["item_type"],
                "last_synced": i["last_synced"],
            }
            for i in db.list_plaid_items()
        ],
        "debt_comparison": debt_comparison,
        "budgets": budgets,
        "analytics": analytics,
        "recent_transactions": transactions[:250],
        "daily_summaries": db.list_daily_summaries(limit=15),
        "weekly_reports": db.list_weekly_reports(limit=12),
        "notification_logs": db.list_notification_logs(limit=25),
        "processed_emails": db.list_processed_emails(limit=15),
        "settings": mask_settings(settings),
        "states": US_STATES,
        "network": {
            "lan_ip": detect_lan_ip(),
            "port": server_port,
        },
    }
    with _SNAPSHOT_CACHE_LOCK:
        if len(_SNAPSHOT_CACHE) >= 8:
            _SNAPSHOT_CACHE.clear()
        _SNAPSHOT_CACHE[cache_key] = (now, result)
    return dict(result)


def parse_csv_transactions(csv_text: str) -> List[Dict[str, Any]]:
    """Flexibly parse bank/credit-card CSV exports into normalized expense rows."""
    cleaned = csv_text.strip()
    if not cleaned:
        return []
    reader = csv.DictReader(io.StringIO(cleaned))
    if not reader.fieldnames:
        return []

    headers = {h.lower().strip(): h for h in reader.fieldnames if h}

    def pick_col(candidates: List[str]) -> Optional[str]:
        for cand in candidates:
            for low, orig in headers.items():
                if cand in low:
                    return orig
        return None

    date_col = pick_col(["date", "posted", "trans"])
    desc_col = pick_col(["description", "merchant", "name", "payee", "memo", "details"])
    amt_col = pick_col(["amount", "debit", "charge", "total", "value"])
    cat_col = pick_col(["category", "type"])

    if not desc_col or not amt_col:
        raise ValueError("CSV must contain at least Description/Merchant and Amount columns.")

    rows: List[Dict[str, Any]] = []
    for raw in reader:
        raw_desc = (raw.get(desc_col) or "").strip()
        raw_amt = (raw.get(amt_col) or "").replace("$", "").replace(",", "").strip()
        if not raw_desc or not raw_amt:
            continue
        try:
            val = float(raw_amt)
        except ValueError:
            continue
        if abs(val) < 0.01:
            continue
        # Skip obvious credit-card payment/refund credits when labeled clearly
        low_desc = raw_desc.lower()
        if any(skip in low_desc for skip in ("autopay payment", "thank you", "direct deposit", "payroll")):
            continue

        raw_date = (raw.get(date_col) or "").strip() if date_col else ""
        parsed_date = date.today().isoformat()
        for fmt in ("%Y-%m-%d", "%m/%d/%Y", "%m/%d/%y", "%Y/%m/%d", "%m-%d-%Y"):
            try:
                parsed_date = datetime.strptime(raw_date[:10], fmt).date().isoformat()
                break
            except ValueError:
                continue

        cat = (raw.get(cat_col) or "").strip() if cat_col else ""
        if not cat or cat.lower() in ("debit", "sale", "purchase", "expense"):
            cat = infer_category(raw_desc)

        rows.append(
            {
                "date": parsed_date,
                "merchant": raw_desc[:80],
                "category": cat,
                "amount": round(abs(val), 2),
                "tx_type": "expense",
                "source": "csv_import",
                "notes": "Imported via CSV",
            }
        )
    return rows


class DailySummaryScheduler(threading.Thread):
    """Lightweight daemon thread that generates & pushes a daily summary once per day."""

    def __init__(self, db: FinanceDB, port: int):
        super().__init__(daemon=True)
        self.db = db
        self.port = port
        self._stop_event = threading.Event()

    def stop(self) -> None:
        self._stop_event.set()

    def run(self) -> None:
        while not self._stop_event.wait(45.0):
            try:
                settings = self.db.get_settings()
                if settings.get("daily_summary_enabled") != "1":
                    continue
                target_hhmm = settings.get("daily_summary_time", "20:00")
                now = datetime.now()
                today_str = now.date().isoformat()
                if now.strftime("%H:%M") < target_hhmm:
                    continue
                if self.db.has_summary_for_date(today_str):
                    continue

                snapshot = build_full_snapshot(self.db, self.port)
                content, model_used = generate_daily_summary(snapshot, settings)
                pushed = False
                if settings.get("ntfy_enabled") == "1" and settings.get("ntfy_topic"):
                    plain = re.sub(r"\*\*", "", content)
                    ok, err = send_ntfy_push(
                        settings.get("ntfy_server", "https://ntfy.sh"),
                        settings.get("ntfy_topic", ""),
                        title=f"BudgetPilot Daily Summary ({today_str})",
                        message=plain[:900],
                        priority="default",
                        tags="bar_chart,memo",
                    )
                    pushed = ok
                    self.db.log_notification(
                        channel="ntfy_android",
                        title=f"Daily Summary ({today_str})",
                        message=plain[:300],
                        priority="default",
                        status="sent" if ok else "failed",
                        error=err,
                    )
                self.db.add_daily_summary(today_str, content, model_used, pushed_to_phone=pushed)
            except Exception:
                # Never crash background thread
                continue


class WeeklyReportScheduler(threading.Thread):
    """Generates a Weekly Spending & Behavioral Deviation Report every Sunday (or if missing for this week)."""

    def __init__(self, db: FinanceDB, port: int):
        super().__init__(daemon=True)
        self.db = db
        self.port = port
        self._stop_event = threading.Event()

    def stop(self) -> None:
        self._stop_event.set()

    def run(self) -> None:
        if not self._stop_event.wait(8.0):
            try:
                if not self.db.has_recent_weekly_report(max_age_days=6):
                    self._run_once(push=False)
            except Exception:
                pass

        while not self._stop_event.wait(300.0):
            try:
                now = datetime.now()
                if now.weekday() == 6 and now.hour >= 19:
                    if not self.db.has_recent_weekly_report(max_age_days=5):
                        self._run_once(push=True)
            except Exception:
                pass

    def _run_once(self, push: bool = False) -> None:
        settings = self.db.get_settings()
        snapshot = build_full_snapshot(self.db, self.port)
        analysis, summary_text, model_used = generate_weekly_spending_report(snapshot, settings)
        self.db.upsert_weekly_report(analysis, summary_text, model=model_used)
        if push and settings.get("ntfy_enabled") == "1" and settings.get("ntfy_topic"):
            plain = re.sub(r"\*\*", "", summary_text)
            ok, err = send_ntfy_push(
                settings.get("ntfy_server", "https://ntfy.sh"),
                settings.get("ntfy_topic", ""),
                title=f"Daikoku Weekly Report ({analysis['week_start']}–{analysis['week_end']})",
                message=plain[:900],
                priority="high" if analysis.get("status") == "off_track" else "default",
                tags="bar_chart,warning" if analysis.get("status") == "off_track" else "bar_chart,white_check_mark",
            )
            self.db.log_notification(
                channel="ntfy_android",
                title=f"Weekly Report ({analysis['week_end']})",
                message=plain[:300],
                priority="default",
                status="sent" if ok else "failed",
                error=err,
            )


class EmailSyncScheduler(threading.Thread):
    """Background daemon that polls IMAP for new Chase/credit-card alert emails when enabled."""

    def __init__(self, db: FinanceDB, port: int):
        super().__init__(daemon=True)
        self.db = db
        self.port = port
        self._stop_event = threading.Event()

    def stop(self) -> None:
        self._stop_event.set()

    def run(self) -> None:
        while not self._stop_event.wait(60.0):
            try:
                settings = self.db.get_settings()
                if settings.get("email_enabled") != "1":
                    continue
                if not settings.get("email_username") or not settings.get("email_password"):
                    continue
                poll_mins = max(1, int(settings.get("email_poll_minutes") or "5"))
                # Run on poll_mins intervals
                if datetime.now().minute % poll_mins != 0:
                    continue
                sync_imap_mailbox(
                    self.db,
                    settings,
                    dispatch_alert_fn=dispatch_purchase_alert,
                    build_snapshot_fn=lambda: build_full_snapshot(self.db, self.port),
                )
            except Exception:
                continue


class PlaidSyncScheduler(threading.Thread):
    """Background daemon that periodically pulls Plaid into finance.db, firing CDC triggers to Android."""

    def __init__(self, db: FinanceDB):
        super().__init__(daemon=True)
        self.db = db
        self._stop_event = threading.Event()

    def stop(self) -> None:
        self._stop_event.set()

    def run(self) -> None:
        while not self._stop_event.wait(60.0):
            try:
                s = self.db.get_settings()
                if not s.get("plaid_access_token") or not s.get("plaid_client_id") or not s.get("plaid_secret"):
                    continue
                poll_mins = max(5, int(s.get("plaid_poll_minutes") or "15"))
                if datetime.now().minute % poll_mins != 0:
                    continue
                sync_plaid_to_server_db(self.db)
            except Exception:
                continue


def make_handler(db: FinanceDB, server_port: int):
    """Create HTTP handler class bound to our SQLite instance."""

    class BudgetPilotHandler(SimpleHTTPRequestHandler):
        def log_message(self, format: str, *args: Any) -> None:
            # Quiet clean logs for API traffic
            if os.environ.get("QUIET_LOGS") == "1":
                return
            super().log_message(format, *args)

        def _client_ip(self) -> str:
            try:
                return str(self.client_address[0])
            except Exception:
                return ""

        def _extract_token(self, qs: Optional[Dict[str, List[str]]] = None, body: Optional[Dict[str, Any]] = None) -> str:
            auth = (self.headers.get("Authorization") or "").strip()
            if auth.lower().startswith("bearer "):
                tok = auth[7:].strip()
                if tok:
                    return tok
            for hdr in ("X-Webhook-Token", "X-BudgetPilot-Token", "X-Daikoku-Token"):
                v = (self.headers.get(hdr) or "").strip()
                if v:
                    return v
            if qs:
                v = (qs.get("token", [""])[0] or "").strip()
                if v:
                    return v
            if body and isinstance(body, dict):
                v = str(body.get("token") or "").strip()
                if v:
                    return v
            return ""

        def _has_valid_token(self, qs: Optional[Dict[str, List[str]]] = None, body: Optional[Dict[str, Any]] = None) -> bool:
            expected = (db.get_settings().get("webhook_token") or "").strip()
            if not expected:
                return True
            provided = self._extract_token(qs=qs, body=body)
            return bool(provided) and hmac.compare_digest(provided, expected)

        def _send_security_and_cors_headers(self) -> None:
            self.send_header("X-Content-Type-Options", "nosniff")
            self.send_header("X-Frame-Options", "SAMEORIGIN")
            self.send_header("Referrer-Policy", "no-referrer")
            origin = (self.headers.get("Origin") or "").strip()
            if origin and _is_allowed_origin(origin):
                self.send_header("Access-Control-Allow-Origin", origin)
                self.send_header("Vary", "Origin")

        def _enforce_policy(
            self,
            path: str,
            qs: Optional[Dict[str, List[str]]] = None,
            body: Optional[Dict[str, Any]] = None,
            allow_unauth_health: bool = False,
        ) -> bool:
            """Enforce IP allowlist (loopback + Tailscale), strict Origin CSRF check, and token auth."""
            cip = self._client_ip()
            if not _is_allowed_client_ip(cip):
                self._send_json({"error": "Forbidden: client network not allowed"}, status=403)
                return False

            origin = (self.headers.get("Origin") or "").strip()
            if origin and not _is_allowed_origin(origin):
                self._send_json({"error": "Forbidden: cross-origin request blocked"}, status=403)
                return False

            if not path.startswith("/api/"):
                return True
            if allow_unauth_health and path == "/api/health":
                return True
            # Local loopback browser UI is trusted (protected against malicious sites via Origin check above);
            # remote Tailscale/network clients MUST authenticate with X-Webhook-Token on all API routes.
            if _is_loopback_ip(cip):
                return True
            if not self._has_valid_token(qs=qs, body=body):
                self._send_json({"error": "Unauthorized: missing or invalid token"}, status=401)
                return False
            return True

        def _send_json(self, payload: Any, status: int = 200) -> None:
            raw = json.dumps(payload).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.send_header("Cache-Control", "no-store")
            self._send_security_and_cors_headers()
            self.end_headers()
            self.wfile.write(raw)

        def _read_json(self) -> Dict[str, Any]:
            length = int(self.headers.get("Content-Length") or 0)
            if length <= 0:
                return {}
            body = self.rfile.read(min(length, 22_000_000))
            if not body:
                return {}
            return json.loads(body.decode("utf-8"))

        def do_OPTIONS(self) -> None:
            if not _is_allowed_client_ip(self._client_ip()):
                self.send_response(HTTPStatus.FORBIDDEN)
                self.end_headers()
                return
            origin = (self.headers.get("Origin") or "").strip()
            if origin and not _is_allowed_origin(origin):
                self.send_response(HTTPStatus.FORBIDDEN)
                self.end_headers()
                return
            self.send_response(HTTPStatus.NO_CONTENT)
            self._send_security_and_cors_headers()
            self.send_header("Access-Control-Allow-Methods", "GET, POST, PUT, DELETE, OPTIONS")
            self.send_header("Access-Control-Allow-Headers", "Content-Type, X-Webhook-Token, X-BudgetPilot-Token, X-Daikoku-Token, Authorization")
            self.end_headers()

        def do_GET(self) -> None:
            parsed = urlparse(self.path)
            path = parsed.path
            qs = parse_qs(parsed.query)

            if not self._enforce_policy(path, qs=qs, allow_unauth_health=True):
                return

            if path == "/api/health":
                trusted = _is_loopback_ip(self._client_ip()) or self._has_valid_token(qs=qs)
                if not trusted:
                    return self._send_json({"ok": True, "app": "daikoku", "port": server_port})
                return self._send_json(
                    {
                        "ok": True,
                        "app": "daikoku",
                        "port": server_port,
                        "lan_ip": detect_lan_ip(),
                        "tailscale_ip": detect_tailscale_ip(),
                        "latest_cdc_seq": db.latest_cdc_seq(),
                        "time": datetime.now().isoformat(timespec="seconds"),
                    }
                )

            if path == "/api/dashboard":
                return self._send_json(build_full_snapshot(db, server_port))

            if path == "/api/transactions":
                cat = qs.get("category", [None])[0]
                limit = int(qs.get("limit", ["300"])[0])
                return self._send_json({"transactions": db.list_transactions(limit=limit, category=cat)})

            if path == "/api/chats":
                threads = db.list_chat_threads(limit=50)
                return self._send_json({"threads": threads, "active_thread_id": threads[0]["id"] if threads else 1})

            if path == "/api/chat":
                threads = db.list_chat_threads(limit=50)
                tid_raw = (qs.get("thread_id", [""])[0] or "").strip()
                valid_ids = {int(t["id"]) for t in threads}
                if tid_raw.isdigit() and int(tid_raw) in valid_ids:
                    tid = int(tid_raw)
                else:
                    tid = int(threads[0]["id"]) if threads else db.get_default_thread_id()
                return self._send_json(
                    {
                        "thread_id": tid,
                        "threads": threads,
                        "messages": db.list_chat_messages(limit=80, thread_id=tid),
                        "pending_actions": db.list_pending_actions(limit=30),
                        "agent_typing": _is_agent_typing(),
                    }
                )

            if path == "/api/agent/actions":
                return self._send_json({"actions": db.list_pending_actions(limit=30)})

            if path == "/api/settings":
                return self._send_json(mask_settings(db.get_settings(), include_token=True))

            if path == "/api/cdc/events":
                if not self._has_valid_token(qs=qs):
                    return self._send_json({"error": "Invalid token"}, status=401)
                since_raw = str(qs.get("since", ["0"])[0] or "0").strip().lower()
                since = db.latest_cdc_seq() if since_raw == "latest" else int(since_raw)
                events = db.list_cdc_events(since_seq=since, limit=200)
                return self._send_json({"latest_seq": db.latest_cdc_seq(), "events": events})

            if path == "/api/cdc/stream":
                if not self._has_valid_token(qs=qs):
                    return self._send_json({"error": "Invalid token"}, status=401)
                since_raw = str(qs.get("since", ["0"])[0] or "0").strip().lower()
                since = db.latest_cdc_seq() if since_raw == "latest" else int(since_raw)
                self.send_response(200)
                self.send_header("Content-Type", "text/event-stream; charset=utf-8")
                self.send_header("Cache-Control", "no-cache")
                self.send_header("Connection", "keep-alive")
                self.send_header("X-Accel-Buffering", "no")
                self._send_security_and_cors_headers()
                self.end_headers()

                last_seq = since
                last_ping = time.time()
                last_sent_typing = _is_agent_typing()
                seen_gen = db.change_generation()
                try:
                    # Send initial hello + latest seq + live typing state
                    hello = json.dumps({"latest_seq": db.latest_cdc_seq(), "connected": True, "typing": last_sent_typing})
                    self.wfile.write(f"event: ready\ndata: {hello}\n\n".encode("utf-8"))
                    self.wfile.flush()
                    while True:
                        flushed = False
                        cur_typing = _is_agent_typing()
                        if cur_typing != last_sent_typing:
                            last_sent_typing = cur_typing
                            self.wfile.write(
                                f"event: typing\ndata: {json.dumps({'typing': cur_typing})}\n\n".encode("utf-8")
                            )
                            flushed = True
                        events = db.list_cdc_events(since_seq=last_seq, limit=50)
                        for ev in events:
                            last_seq = ev["seq"]
                            data_str = json.dumps(ev)
                            frame = f"id: {last_seq}\nevent: cdc\ndata: {data_str}\n\n"
                            self.wfile.write(frame.encode("utf-8"))
                            flushed = True
                        if flushed:
                            self.wfile.flush()
                            last_ping = time.time()
                        elif time.time() - last_ping >= 10.0:
                            self.wfile.write(b": keepalive\n\n")
                            self.wfile.flush()
                            last_ping = time.time()
                        # Event-driven wait: zero idle SQLite polling, <5ms wakeup on writes or typing changes
                        wait_for = max(0.1, 10.0 - (time.time() - last_ping))
                        seen_gen = db.wait_for_change(seen_gen, timeout=wait_for)
                except (BrokenPipeError, ConnectionResetError, OSError):
                    return
                return

            if path == "/api/reports/weekly":
                reports = db.list_weekly_reports(limit=12)
                return self._send_json({"reports": reports, "latest": reports[0] if reports else None})

            if path == "/api/payoff-plan":
                raw_plan = (db.get_settings().get("payoff_plan_json") or "").strip()
                parsed_plan = None
                if raw_plan:
                    try:
                        parsed_plan = json.loads(raw_plan)
                    except Exception:
                        parsed_plan = None
                return self._send_json({"payoff_plan": parsed_plan})

            if path == "/api/ota/latest":
                meta = _read_ota_metadata()
                if not meta:
                    return self._send_json({"available": False})
                return self._send_json(meta)

            if path == "/api/ota/apk":
                meta = _read_ota_metadata()
                apk_path = os.path.join(OTA_DIR, "daikoku-latest.apk")
                if not meta or not os.path.isfile(apk_path):
                    return self._send_json({"error": "No OTA APK published yet"}, status=404)
                size_bytes = os.path.getsize(apk_path)
                self.send_response(200)
                self.send_header("Content-Type", "application/vnd.android.package-archive")
                self.send_header("Content-Length", str(size_bytes))
                self.send_header("Cache-Control", "no-store")
                self.send_header("Content-Disposition", 'attachment; filename="daikoku-latest.apk"')
                if meta.get("sha256"):
                    self.send_header("X-Content-SHA256", str(meta["sha256"]))
                self._send_security_and_cors_headers()
                self.end_headers()
                with open(apk_path, "rb") as fh:
                    while True:
                        chunk = fh.read(65536)
                        if not chunk:
                            break
                        try:
                            self.wfile.write(chunk)
                        except (BrokenPipeError, ConnectionResetError, OSError):
                            return
                return

            m_att = re.match(r"^/api/attachments/([a-f0-9]{32}(?:\.[a-z0-9]{1,8})?)$", path)
            if m_att:
                att_id = m_att.group(1)
                att_root = os.path.realpath(ATTACHMENTS_DIR)
                full_att = os.path.realpath(os.path.join(att_root, att_id))
                if os.path.commonpath([att_root, full_att]) != att_root or not os.path.isfile(full_att):
                    return self._send_json({"error": "Attachment not found"}, status=404)
                mime, _ = mimetypes.guess_type(full_att)
                with open(full_att, "rb") as fh:
                    raw = fh.read()
                self.send_response(200)
                self.send_header("Content-Type", mime or "application/octet-stream")
                self.send_header("Content-Length", str(len(raw)))
                self.send_header("Cache-Control", "private, max-age=3600")
                self.send_header("Content-Disposition", f'inline; filename="{att_id}"')
                self._send_security_and_cors_headers()
                self.end_headers()
                self.wfile.write(raw)
                return

            if path == "/api/gemini/models":
                settings = db.get_settings()
                api_key = settings.get("gemini_api_key") or os.environ.get("GEMINI_API_KEY") or ""
                models, err = list_available_gemini_models(api_key)
                if err:
                    return self._send_json({"error": err, "models": []}, status=400)
                return self._send_json({"models": models})

            if path == "/api/data/export":
                payload = json.dumps(db.export_all(), indent=2).encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Type", "application/json; charset=utf-8")
                self.send_header("Content-Disposition", f'attachment; filename="daikoku-export-{date.today().isoformat()}.json"')
                self.send_header("Content-Length", str(len(payload)))
                self._send_security_and_cors_headers()
                self.end_headers()
                self.wfile.write(payload)
                return

            # Serve static files
            self._serve_static(path)

        def _serve_static(self, req_path: str) -> None:
            rel = "index.html" if req_path in ("/", "") else req_path.lstrip("/")
            # Prevent path traversal via canonical commonpath check
            static_root = os.path.realpath(STATIC_DIR)
            full_path = os.path.realpath(os.path.join(static_root, rel))
            if os.path.commonpath([static_root, full_path]) != static_root or not os.path.isfile(full_path):
                # Fallback to index.html for SPA routes
                full_path = os.path.join(static_root, "index.html")
            if not os.path.isfile(full_path):
                self.send_error(404, "Not found")
                return
            mime, _ = mimetypes.guess_type(full_path)
            with open(full_path, "rb") as fh:
                data = fh.read()
            self.send_response(200)
            self.send_header("Content-Type", f"{mime or 'application/octet-stream'}; charset=utf-8" if (mime or "").startswith("text/") or mime in ("application/javascript", "application/json") else (mime or "application/octet-stream"))
            self.send_header("Content-Length", str(len(data)))
            self.send_header("Cache-Control", "no-cache")
            self._send_security_and_cors_headers()
            self.end_headers()
            self.wfile.write(data)

        def do_POST(self) -> None:
            parsed = urlparse(self.path)
            path = parsed.path
            qs = parse_qs(parsed.query)
            try:
                body = self._read_json()
            except Exception as exc:
                return self._send_json({"error": f"Invalid JSON: {exc}"}, status=400)

            if not self._enforce_policy(path, qs=qs, body=body):
                return

            try:
                if path == "/api/profile":
                    db.update_profile(body)
                    return self._send_json(build_full_snapshot(db, server_port))

                if path == "/api/rent/simulate":
                    profile = db.get_profile()
                    debts = db.list_debts()
                    budgets = db.list_budgets()
                    paycheck = calculate_paycheck(profile)
                    disc = sum(float(b["monthly_limit"]) for b in budgets if b.get("kind") == "discretionary")
                    sim = calculate_rent_affordability(
                        paycheck=paycheck,
                        debts=debts,
                        candidate_rent=float(body.get("candidate_rent", profile.get("candidate_rent", 1500))),
                        utilities_monthly=float(body.get("utilities_monthly", profile.get("utilities_monthly", 175))),
                        non_rent_essentials=float(body.get("non_rent_essentials", profile.get("non_rent_essentials", 750))),
                        discretionary_budget=disc or 450.0,
                    )
                    return self._send_json(sim)

                if path == "/api/debts":
                    debt = db.add_debt(body)
                    return self._send_json({"debt": debt, "snapshot": build_full_snapshot(db, server_port)}, status=201)

                if path == "/api/budgets":
                    updated = db.upsert_budget(
                        str(body.get("category", "")),
                        float(body.get("monthly_limit") or 0.0),
                        str(body.get("kind", "discretionary")),
                    )
                    return self._send_json({"budget": updated, "snapshot": build_full_snapshot(db, server_port)})

                if path == "/api/transactions":
                    src = str(body.get("source") or "manual").strip().lower()
                    notes_l = str(body.get("notes") or "").lower()
                    # Block balance/statement notifications from ever polluting transactions
                    if any(bad in notes_l for bad in ("balance is", "statement balance", "available credit", "payment received")):
                        return self._send_json({"skipped": True, "reason": "Non-purchase balance alert"}, status=200)
                    # Deduplicate live/email purchase alerts against Plaid or earlier alerts (±2 days, same amount)
                    if src in ("live_alert", "email_alert", "notification"):
                        existing_match = db.has_similar_transaction(
                            str(body.get("date") or date.today().isoformat())[:10],
                            float(body.get("amount") or 0.0),
                            window_days=2,
                        )
                        if existing_match:
                            return self._send_json(
                                {"transaction": existing_match, "deduplicated": True, "snapshot": build_full_snapshot(db, server_port)},
                                status=200,
                            )
                    tx = db.add_transaction(body)
                    snapshot = build_full_snapshot(db, server_port)
                    alert = dispatch_purchase_alert(db, tx, snapshot["analytics"])
                    snapshot["notification_logs"] = db.list_notification_logs(limit=25)
                    return self._send_json({"transaction": tx, "alert": alert, "snapshot": snapshot}, status=201)

                if path == "/api/transactions/import-csv":
                    csv_text = str(body.get("csv_text") or "")
                    parsed_rows = parse_csv_transactions(csv_text)
                    inserted = [db.add_transaction(r) for r in parsed_rows]
                    return self._send_json(
                        {"imported_count": len(inserted), "snapshot": build_full_snapshot(db, server_port)}
                    )

                if path == "/api/webhook/transaction":
                    if not body.get("local_test") and not self._has_valid_token(qs=qs, body=body):
                        return self._send_json({"error": "Invalid webhook token"}, status=401)

                    if body.get("raw_text"):
                        tx_payload = parse_android_notification(str(body["raw_text"]))
                    else:
                        tx_payload = {
                            "amount": float(body.get("amount") or 0.0),
                            "merchant": str(body.get("merchant") or "Android Purchase"),
                            "category": str(body.get("category") or "Auto"),
                            "notes": str(body.get("notes") or "Android webhook capture"),
                        }
                    tx_payload["source"] = "android_webhook"
                    if body.get("date"):
                        tx_payload["date"] = str(body["date"])[:10]

                    tx = db.add_transaction(tx_payload)
                    snapshot = build_full_snapshot(db, server_port)
                    alert = dispatch_purchase_alert(db, tx, snapshot["analytics"])
                    snapshot["notification_logs"] = db.list_notification_logs(limit=25)
                    return self._send_json({"transaction": tx, "alert": alert, "snapshot": snapshot}, status=201)

                if path == "/api/chats":
                    title = str(body.get("title") or "New Chat").strip() or "New Chat"
                    created = db.create_chat_thread(title)
                    return self._send_json(
                        {
                            "thread": created,
                            "thread_id": created["id"],
                            "threads": db.list_chat_threads(limit=50),
                            "messages": [],
                        },
                        status=201,
                    )

                if path == "/api/chat":
                    user_msg = str(body.get("message") or "").strip()
                    client_msg_id = str(body.get("client_msg_id") or "").strip()
                    tid_in = body.get("thread_id")
                    tid = int(tid_in) if tid_in is not None and str(tid_in).isdigit() else db.get_default_thread_id()
                    raw_attachments = body.get("attachments") if isinstance(body.get("attachments"), list) else []
                    if not user_msg and not raw_attachments:
                        return self._send_json({"error": "Message or attachment required"}, status=400)
                    if not user_msg and raw_attachments:
                        names = ", ".join(str(a.get("name") or "file") for a in raw_attachments[:3])
                        user_msg = f"Please analyze the attached file(s): {names}"
                    if _is_duplicate_chat_request(client_msg_id, user_msg, db):
                        msgs = db.list_chat_messages(limit=80, thread_id=tid)
                        last_asst = next((m for m in reversed(msgs) if m.get("role") == "assistant"), None)
                        return self._send_json(
                            {
                                "deduplicated": True,
                                "thread_id": tid,
                                "threads": db.list_chat_threads(limit=50),
                                "reply": last_asst,
                                "messages": msgs,
                                "pending_actions": db.list_pending_actions(limit=30),
                                "snapshot": build_full_snapshot(db, server_port),
                            }
                        )
                    internal_atts, public_atts = _save_chat_attachments(raw_attachments)
                    history = db.list_chat_messages(limit=20, thread_id=tid)
                    _set_agent_run_delta(1, db)
                    try:
                        user_art = json.dumps({"attachments": public_atts}) if public_atts else ""
                        db.add_chat_message("user", user_msg, artifacts_json=user_art, thread_id=tid)
                        reply, model_used, artifacts = run_coach_agent(
                            user_msg,
                            history,
                            db,
                            lambda: build_full_snapshot(db, server_port),
                            db.get_settings(),
                            attachments=internal_atts,
                        )
                        saved_reply = db.add_chat_message(
                            "assistant",
                            reply,
                            model=model_used,
                            artifacts_json=json.dumps(artifacts),
                            thread_id=tid,
                        )
                    finally:
                        _set_agent_run_delta(-1, db)
                    return self._send_json(
                        {
                            "thread_id": tid,
                            "threads": db.list_chat_threads(limit=50),
                            "reply": saved_reply,
                            "messages": db.list_chat_messages(limit=80, thread_id=tid),
                            "pending_actions": db.list_pending_actions(limit=30),
                            "snapshot": build_full_snapshot(db, server_port),
                        }
                    )

                if path == "/api/reports/weekly/generate":
                    snapshot = build_full_snapshot(db, server_port)
                    settings = db.get_settings()
                    analysis, summary_text, model_used = generate_weekly_spending_report(snapshot, settings)
                    saved = db.upsert_weekly_report(analysis, summary_text, model=model_used)
                    return self._send_json(
                        {
                            "ok": True,
                            "report": saved,
                            "reports": db.list_weekly_reports(limit=12),
                            "snapshot": build_full_snapshot(db, server_port),
                        }
                    )

                if path == "/api/agent/actions/confirm-all":
                    ids = body.get("ids") if isinstance(body.get("ids"), list) else None
                    res = confirm_all_pending_actions(db, ids)
                    return self._send_json(
                        {
                            **res,
                            "pending_actions": db.list_pending_actions(limit=30),
                            "snapshot": build_full_snapshot(db, server_port),
                        },
                        status=200 if res.get("confirmed_count", 0) > 0 else 400,
                    )

                if path == "/api/agent/actions/cancel-all":
                    ids = body.get("ids") if isinstance(body.get("ids"), list) else None
                    res = cancel_all_pending_actions(db, ids)
                    return self._send_json(
                        {
                            **res,
                            "pending_actions": db.list_pending_actions(limit=30),
                        }
                    )

                m_act_confirm = re.match(r"^/api/agent/actions/(\d+)/confirm$", path)
                if m_act_confirm:
                    aid = int(m_act_confirm.group(1))
                    res = execute_confirmed_action(db, aid)
                    return self._send_json(
                        {
                            **res,
                            "pending_actions": db.list_pending_actions(limit=30),
                            "snapshot": build_full_snapshot(db, server_port),
                        },
                        status=200 if res.get("ok") else 400,
                    )

                m_act_cancel = re.match(r"^/api/agent/actions/(\d+)/cancel$", path)
                if m_act_cancel:
                    aid = int(m_act_cancel.group(1))
                    res = cancel_pending_action(db, aid)
                    return self._send_json(
                        {
                            **res,
                            "pending_actions": db.list_pending_actions(limit=30),
                        },
                        status=200 if res.get("ok") else 400,
                    )

                if path == "/api/analytics/forecast":
                    snap = build_full_snapshot(db, server_port)
                    fc = run_financial_forecast(
                        snap,
                        years=int(body.get("years") or 5),
                        extra_monthly_override=body.get("extra_monthly"),
                        spend_cut_monthly=float(body.get("spend_cut_monthly") or 0.0),
                        expected_return_pct=float(body.get("expected_return_pct") or 8.0),
                        volatility_pct=float(body.get("volatility_pct") or 15.0),
                        inflation_pct=float(body.get("inflation_pct") or 3.0),
                        salary_growth_pct=float(body.get("salary_growth_pct") or 3.0),
                        real_dollars=bool(body.get("real_dollars", True)),
                        trials=int(body.get("trials") or 400),
                        strategy=str(body.get("strategy") or "avalanche"),
                        lump_sum=float(body.get("lump_sum") or 0.0),
                        use_budget_model=bool(body.get("use_budget_model", False)),
                        gross_annual_override=body.get("gross_annual"),
                        est_rent=body.get("est_rent"),
                        est_utilities=body.get("est_utilities"),
                        est_food=body.get("est_food"),
                        est_other_living=body.get("est_other_living"),
                        est_savings=float(body.get("est_savings") or 0.0),
                        est_invest=float(body.get("est_invest") or 0.0),
                        custom_items=body.get("custom_items") if isinstance(body.get("custom_items"), list) else None,
                        equity_shares=float(body.get("equity_shares") or 0.0),
                        equity_share_price=float(body.get("equity_share_price") or 0.0),
                    )
                    return self._send_json(fc)

                if path == "/api/payoff-plan":
                    strategy = "snowball" if str(body.get("strategy") or "").lower() == "snowball" else "avalanche"
                    use_budget_model = bool(body.get("use_budget_model", True))
                    extra_m = max(0.0, float(body.get("extra_monthly") or 0.0))
                    spend_cut = max(0.0, float(body.get("spend_cut_monthly") or 0.0))
                    lump_sum = max(0.0, float(body.get("lump_sum") or 0.0))
                    years = max(1, min(15, int(body.get("years") or 5)))
                    exp_ret = float(body.get("expected_return_pct") or 8.0)
                    infl = float(body.get("inflation_pct") or 3.0)
                    real_d = bool(body.get("real_dollars", True))

                    snap_pre = build_full_snapshot(db, server_port)
                    fc = run_financial_forecast(
                        snap_pre,
                        years=years,
                        extra_monthly_override=extra_m,
                        spend_cut_monthly=spend_cut,
                        expected_return_pct=exp_ret,
                        inflation_pct=infl,
                        real_dollars=real_d,
                        strategy=strategy,
                        lump_sum=lump_sum,
                        use_budget_model=use_budget_model,
                        gross_annual_override=body.get("gross_annual"),
                        est_rent=body.get("est_rent"),
                        est_utilities=body.get("est_utilities"),
                        est_food=body.get("est_food"),
                        est_other_living=body.get("est_other_living"),
                        est_savings=float(body.get("est_savings") or 0.0),
                        est_invest=float(body.get("est_invest") or 0.0),
                        custom_items=body.get("custom_items") if isinstance(body.get("custom_items"), list) else None,
                        equity_shares=float(body.get("equity_shares") or 0.0),
                        equity_share_price=float(body.get("equity_share_price") or 0.0),
                    )
                    effective_extra = float(fc["params"]["extra_monthly"])
                    prof_updates: Dict[str, Any] = {
                        "extra_debt_payment": effective_extra,
                        "debt_strategy": strategy,
                    }
                    if body.get("gross_annual") is not None and float(body["gross_annual"]) > 0:
                        prof_updates["gross_annual"] = float(body["gross_annual"])
                    if body.get("est_rent") is not None:
                        prof_updates["candidate_rent"] = float(body["est_rent"])
                    if body.get("est_utilities") is not None:
                        prof_updates["utilities_monthly"] = float(body["est_utilities"])
                    db.update_profile(prof_updates)

                    plan = {
                        "strategy": strategy,
                        "use_budget_model": use_budget_model,
                        "gross_annual": fc["params"]["gross_annual"],
                        "extra_monthly": effective_extra,
                        "monthly_debt_budget": fc["params"]["monthly_debt_budget"],
                        "spend_cut_monthly": spend_cut,
                        "lump_sum": lump_sum,
                        "est_rent": fc["params"]["est_rent"],
                        "est_utilities": fc["params"]["est_utilities"],
                        "est_food": fc["params"]["est_food"],
                        "est_other_living": fc["params"]["est_other_living"],
                        "est_savings": fc["params"]["est_savings"],
                        "est_invest": fc["params"]["est_invest"],
                        "equity_shares": fc["params"]["equity_shares"],
                        "equity_share_price": fc["params"]["equity_share_price"],
                        "equity_value": fc["params"]["equity_value"],
                        "custom_items": fc["params"]["custom_items"],
                        "years": years,
                        "expected_return_pct": exp_ret,
                        "inflation_pct": infl,
                        "real_dollars": real_d,
                        "debt_free_date": fc["milestones"]["debt_free"]["date"],
                        "cards_paid_date": fc["milestones"]["cards_paid_off"]["date"],
                        "account_payoffs": fc["account_payoffs"],
                        "saved_at": datetime.now().strftime("%Y-%m-%d %H:%M"),
                    }
                    db.update_settings({"payoff_plan_json": json.dumps(plan)})
                    db.emit_cdc_event(
                        "payoff_plan",
                        "UPDATE",
                        "1",
                        {
                            "strategy": strategy,
                            "debt_free_date": plan["debt_free_date"],
                            "saved_at": plan["saved_at"],
                        },
                    )
                    return self._send_json({"ok": True, "payoff_plan": plan, "forecast": fc, "snapshot": build_full_snapshot(db, server_port)})

                if path == "/api/summaries/generate":
                    snapshot = build_full_snapshot(db, server_port)
                    settings = db.get_settings()
                    content, model_used = generate_daily_summary(snapshot, settings)
                    today_str = date.today().isoformat()
                    pushed = False
                    push_err = ""
                    if body.get("push_to_phone") and settings.get("ntfy_topic"):
                        plain = re.sub(r"\*\*", "", content)
                        pushed, push_err = send_ntfy_push(
                            settings.get("ntfy_server", "https://ntfy.sh"),
                            settings.get("ntfy_topic", ""),
                            title=f"BudgetPilot Daily Briefing ({today_str})",
                            message=plain[:950],
                            priority="default",
                            tags="bar_chart,memo",
                        )
                        db.log_notification(
                            channel="ntfy_android",
                            title=f"Daily Briefing ({today_str})",
                            message=plain[:300],
                            priority="default",
                            status="sent" if pushed else "failed",
                            error=push_err,
                        )
                    summary = db.add_daily_summary(today_str, content, model_used, pushed_to_phone=pushed)
                    return self._send_json(
                        {
                            "summary": summary,
                            "push_error": push_err,
                            "daily_summaries": db.list_daily_summaries(limit=15),
                            "notification_logs": db.list_notification_logs(limit=25),
                        }
                    )

                if path == "/api/settings":
                    # Normalize booleans to "1"/"0"
                    normalized = dict(body)
                    for bool_key in ("ntfy_enabled", "daily_summary_enabled", "email_enabled"):
                        if bool_key in normalized:
                            normalized[bool_key] = "1" if normalized[bool_key] in (True, 1, "1", "true") else "0"
                    db.update_settings(normalized)
                    return self._send_json({"settings": mask_settings(db.get_settings())})

                if path == "/api/plaid/link-token":
                    if body:
                        db.update_settings(body)
                    s = db.get_settings()
                    res, err = create_hosted_link(
                        s.get("plaid_client_id", ""), s.get("plaid_secret", ""), s.get("plaid_env", "production")
                    )
                    if err:
                        return self._send_json({"error": err}, status=400)
                    db.update_settings({"plaid_link_token": res["link_token"]})
                    return self._send_json(res)

                if path == "/api/plaid/complete-link":
                    if body:
                        db.update_settings(body)
                    s = db.get_settings()
                    ex, err = complete_hosted_link(
                        s.get("plaid_client_id", ""),
                        s.get("plaid_secret", ""),
                        s.get("plaid_env", "production"),
                        s.get("plaid_link_token", ""),
                    )
                    if err:
                        return self._send_json({"error": err}, status=400)
                    db.update_settings(
                        {"plaid_access_token": ex["access_token"], "plaid_institution_name": ex["institution_name"]}
                    )
                    sync_res = sync_plaid_to_server_db(db)
                    sync_res["institution_name"] = ex["institution_name"]
                    sync_res["snapshot"] = build_full_snapshot(db, server_port)
                    return self._send_json(sync_res)

                if path == "/api/plaid/sandbox-connect":
                    if body:
                        db.update_settings({**body, "plaid_env": "sandbox"})
                    s = db.get_settings()
                    ex, err = connect_sandbox_instant(s.get("plaid_client_id", ""), s.get("plaid_secret", ""))
                    if err:
                        return self._send_json({"error": err}, status=400)
                    db.update_settings(
                        {"plaid_access_token": ex["access_token"], "plaid_institution_name": ex["institution_name"]}
                    )
                    sync_res = sync_plaid_to_server_db(db)
                    sync_res["snapshot"] = build_full_snapshot(db, server_port)
                    return self._send_json(sync_res)

                if path == "/api/plaid/sync":
                    sync_res = sync_plaid_to_server_db(db)
                    sync_res["snapshot"] = build_full_snapshot(db, server_port)
                    return self._send_json(sync_res, status=200 if sync_res.get("ok") else 400)

                if path == "/api/email/sync":
                    settings = db.get_settings()
                    res = sync_imap_mailbox(
                        db,
                        settings,
                        dispatch_alert_fn=dispatch_purchase_alert,
                        build_snapshot_fn=lambda: build_full_snapshot(db, server_port),
                    )
                    res["snapshot"] = build_full_snapshot(db, server_port)
                    return self._send_json(res, status=200 if res.get("ok") else 400)

                if path == "/api/email/test-parse":
                    subject = str(body.get("subject") or "")
                    email_body = str(body.get("body") or "")
                    sender = str(body.get("sender") or "no.reply.alerts@chase.com")
                    parsed = parse_card_alert_email(subject, email_body, sender=sender)
                    if not parsed:
                        return self._send_json(
                            {"error": "Could not detect a card purchase or balance alert in that email text."},
                            status=400,
                        )
                    imported_tx = None
                    alert = None
                    if body.get("import_now") and parsed["kind"] == "transaction":
                        imported_tx = db.add_transaction(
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
                        snap = build_full_snapshot(db, server_port)
                        alert = dispatch_purchase_alert(db, imported_tx, snap["analytics"])
                        snap["notification_logs"] = db.list_notification_logs(limit=25)
                        return self._send_json(
                            {"parsed": parsed, "transaction": imported_tx, "alert": alert, "snapshot": snap}
                        )
                    return self._send_json({"parsed": parsed})

                if path == "/api/notifications/test":
                    settings = db.get_settings()
                    topic = str(body.get("ntfy_topic") or settings.get("ntfy_topic") or "").strip()
                    configured_server = (settings.get("ntfy_server") or "https://ntfy.sh").strip()
                    requested_server = str(body.get("ntfy_server") or configured_server).strip()
                    # Prevent SSRF: only allow the configured ntfy server or official https://ntfy.sh
                    if requested_server not in (configured_server, "https://ntfy.sh"):
                        return self._send_json(
                            {"error": "ntfy_server must match configured settings or https://ntfy.sh"},
                            status=400,
                        )
                    server = requested_server
                    ok, err = send_ntfy_push(
                        server,
                        topic,
                        title="Daikoku Test Alert",
                        message="Connected! Real-time purchase alerts & daily summaries will appear on your Android phone right here.",
                        priority="high",
                        tags="white_check_mark,moneybag",
                    )
                    log = db.log_notification(
                        channel="ntfy_android",
                        title="Daikoku Test Alert",
                        message="Android push connection test",
                        priority="high",
                        status="sent" if ok else "failed",
                        error=err,
                    )
                    return self._send_json(
                        {"ok": ok, "error": err, "log": log, "notification_logs": db.list_notification_logs(limit=25)}
                    )

                if path == "/api/sync/full":
                    if not self._has_valid_token(qs=qs, body=body):
                        return self._send_json({"error": "Invalid token"}, status=401)

                    backed_up_tx = 0
                    backed_up_debts = 0

                    # 1. Backup Plaid settings & multi-institution items from phone if provided
                    plaid_in = body.get("plaid")
                    if isinstance(plaid_in, dict):
                        plaid_updates = {}
                        for k in (
                            "plaid_env",
                            "plaid_client_id",
                            "plaid_secret",
                            "plaid_access_token",
                            "plaid_institution_name",
                            "plaid_cursor",
                        ):
                            v = str(plaid_in.get(k) or "").strip()
                            if v:
                                plaid_updates[k] = v
                        if plaid_updates:
                            db.update_settings(plaid_updates)

                    plaid_items_in = body.get("plaid_items")
                    if isinstance(plaid_items_in, list):
                        for item in plaid_items_in:
                            if isinstance(item, dict) and str(item.get("access_token") or "").strip():
                                db.upsert_plaid_item(
                                    institution_name=str(item.get("institution_name") or "Institution"),
                                    item_type=str(item.get("item_type") or "bank"),
                                    access_token=str(item["access_token"]),
                                    cursor=str(item.get("cursor") or ""),
                                )

                    investments_in = body.get("investments")
                    if isinstance(investments_in, list):
                        for inv in investments_in:
                            if isinstance(inv, dict) and str(inv.get("account_name") or "").strip():
                                db.upsert_investment(
                                    account_name=str(inv["account_name"]),
                                    institution_name=str(inv.get("institution_name") or ""),
                                    account_type=str(inv.get("account_type") or "brokerage"),
                                    balance=float(inv.get("balance", 0.0)),
                                    cost_basis=float(inv.get("cost_basis", 0.0)),
                                    holdings_count=int(inv.get("holdings_count", 0)),
                                )

                    # 2. Backup profile from phone if provided
                    prof_in = body.get("profile")
                    if isinstance(prof_in, dict) and prof_in:
                        db.update_profile(prof_in)

                    # 3. Backup budgets
                    budgets_in = body.get("budgets")
                    if isinstance(budgets_in, list):
                        for b in budgets_in:
                            if isinstance(b, dict) and b.get("category"):
                                db.upsert_budget(
                                    str(b["category"]),
                                    float(b.get("monthly_limit", 0.0)),
                                    str(b.get("kind", "discretionary")),
                                )

                    # 4. Debts: Mac server (Plaid + Nelnet CSV) is the single source of truth; do not re-import stale phone debts.
                    backed_up_debts = 0

                    # 5. Backup transactions (deduplicated)
                    tx_in = body.get("transactions")
                    if isinstance(tx_in, list):
                        existing_tx = db.list_transactions(limit=2000)
                        seen = {
                            (
                                str(t["date"])[:10],
                                str(t["merchant"]).strip().lower(),
                                round(float(t["amount"]), 2),
                            )
                            for t in existing_tx
                        }
                        for t in tx_in:
                            if not isinstance(t, dict):
                                continue
                            amt = float(t.get("amount", 0.0))
                            merch = str(t.get("merchant") or "").strip()
                            dt = str(t.get("date") or date.today().isoformat())[:10]
                            notes = str(t.get("notes") or "").strip()
                            src = str(t.get("source") or "phone").strip().lower()
                            # Block balance/statement alerts from ever polluting spending (legitimate purchase alerts reconcile with Plaid)
                            notes_l = notes.lower()
                            if any(bad in notes_l for bad in ("balance is", "statement balance", "available credit", "payment received")):
                                continue
                            if not merch or merch.lower() == "null" or amt <= 0:
                                continue
                            if src in ("live_alert", "email_alert", "notification") and db.has_similar_transaction(dt, amt, window_days=2):
                                continue
                            sig = (dt, merch.lower(), round(amt, 2))
                            if sig in seen:
                                continue
                            db.add_transaction(
                                {
                                    "date": dt,
                                    "merchant": merch,
                                    "category": str(t.get("category") or "Auto"),
                                    "amount": amt,
                                    "tx_type": str(t.get("tx_type") or "expense"),
                                    "source": str(t.get("source") or "phone"),
                                    "notes": notes,
                                }
                            )
                            seen.add(sig)
                            backed_up_tx += 1

                    # 5b. Chat messages: Mac server is the canonical single source of truth
                    # (all Desktop & Mobile chats route through POST /api/chat and stream via SSE).

                    # 6. Optionally pull fresh Plaid data on the server across ALL linked institutions
                    plaid_res = {"ok": False, "added": 0, "accounts_synced": 0, "investments_synced": 0}
                    if body.get("sync_plaid", True):
                        if db.list_plaid_items():
                            plaid_res = sync_plaid_to_server_db(db)

                    # 7. Return canonical server state (last 35 days of tx to keep phone lightweight)
                    cutoff = (date.today() - timedelta(days=35)).isoformat()
                    recent_tx = [
                        t for t in db.list_transactions(limit=500) if str(t.get("date", "")) >= cutoff
                    ]
                    raw_plan = (db.get_settings().get("payoff_plan_json") or "").strip()
                    synced_plan = None
                    if raw_plan:
                        try:
                            synced_plan = json.loads(raw_plan)
                        except Exception:
                            synced_plan = None
                    return self._send_json(
                        {
                            "ok": True,
                            "latest_cdc_seq": db.latest_cdc_seq(),
                            "profile": db.get_profile(),
                            "budgets": db.list_budgets(),
                            "debts": db.list_debts(),
                            "investments": db.list_investments(),
                            "transactions": recent_tx,
                            "chat_messages": db.list_chat_messages(limit=80),
                            "weekly_reports": db.list_weekly_reports(limit=12),
                            "payoff_plan": synced_plan,
                            "summary": {
                                "backed_up_tx": backed_up_tx,
                                "backed_up_debts": backed_up_debts,
                                "plaid_added": int(plaid_res.get("added", 0)) if plaid_res.get("ok") else 0,
                                "plaid_ok": bool(plaid_res.get("ok", False)),
                                "synced_at": datetime.now().strftime("%H:%M:%S"),
                            },
                        }
                    )

                if path == "/api/ota/notify":
                    meta = _read_ota_metadata()
                    if not meta:
                        return self._send_json({"error": "No OTA APK published yet"}, status=404)
                    db.emit_cdc_event(
                        "ota_release",
                        "UPDATE",
                        str(meta.get("version_code") or "1"),
                        {
                            "version_code": meta.get("version_code"),
                            "version_name": meta.get("version_name"),
                            "release_notes": meta.get("release_notes", ""),
                            "built_at": meta.get("built_at", ""),
                        },
                    )
                    return self._send_json({"ok": True, "ota": meta})

                if path == "/api/data/reset-demo":
                    db.reset_to_demo()
                    return self._send_json(build_full_snapshot(db, server_port))

                if path == "/api/data/clear-demo":
                    db.wipe_demo_for_fresh_start()
                    return self._send_json(build_full_snapshot(db, server_port))

                return self._send_json({"error": f"Unknown endpoint: {path}"}, status=404)

            except ValueError as exc:
                return self._send_json({"error": str(exc)}, status=400)
            except Exception as exc:
                return self._send_json({"error": f"Server error: {exc}"}, status=500)

        def do_PUT(self) -> None:
            parsed = urlparse(self.path)
            path = parsed.path
            qs = parse_qs(parsed.query)
            try:
                body = self._read_json()
            except Exception as exc:
                return self._send_json({"error": f"Invalid JSON: {exc}"}, status=400)

            if not self._enforce_policy(path, qs=qs, body=body):
                return

            m_chat = re.match(r"^/api/chats/(\d+)$", path)
            if m_chat:
                tid = int(m_chat.group(1))
                title = str(body.get("title") or "").strip()
                if not title:
                    return self._send_json({"error": "Title cannot be empty"}, status=400)
                updated = db.rename_chat_thread(tid, title)
                if not updated:
                    return self._send_json({"error": "Chat not found"}, status=404)
                return self._send_json({"thread": updated, "threads": db.list_chat_threads(limit=50)})

            m = re.match(r"^/api/debts/(\d+)$", path)
            if m:
                debt_id = int(m.group(1))
                updated = db.update_debt(debt_id, body)
                if not updated:
                    return self._send_json({"error": "Debt not found"}, status=404)
                return self._send_json({"debt": updated, "snapshot": build_full_snapshot(db, server_port)})

            return self._send_json({"error": f"Unknown PUT endpoint: {path}"}, status=404)

        def do_DELETE(self) -> None:
            parsed = urlparse(self.path)
            path = parsed.path
            qs = parse_qs(parsed.query)
            if not self._enforce_policy(path, qs=qs):
                return

            m_debt = re.match(r"^/api/debts/(\d+)$", path)
            if m_debt:
                ok = db.delete_debt(int(m_debt.group(1)))
                return self._send_json({"deleted": ok, "snapshot": build_full_snapshot(db, server_port)})

            m_tx = re.match(r"^/api/transactions/(\d+)$", path)
            if m_tx:
                ok = db.delete_transaction(int(m_tx.group(1)))
                return self._send_json({"deleted": ok, "snapshot": build_full_snapshot(db, server_port)})

            m_chat_del = re.match(r"^/api/chats/(\d+)$", path)
            if m_chat_del:
                tid = int(m_chat_del.group(1))
                deleted, next_id = db.delete_chat_thread(tid)
                return self._send_json(
                    {
                        "deleted": deleted,
                        "active_thread_id": next_id,
                        "threads": db.list_chat_threads(limit=50),
                        "messages": db.list_chat_messages(limit=80, thread_id=next_id),
                    }
                )

            if path == "/api/chat":
                tid_raw = (qs.get("thread_id", [""])[0] or "").strip()
                tid = int(tid_raw) if tid_raw.isdigit() else db.get_default_thread_id()
                db.clear_chat(thread_id=tid)
                return self._send_json({"cleared": True, "thread_id": tid, "messages": []})

            return self._send_json({"error": f"Unknown DELETE endpoint: {path}"}, status=404)

    return BudgetPilotHandler


class DaikokuDualStackServer(ThreadingHTTPServer):
    """Dual-stack IPv4+IPv6 ThreadingHTTPServer with SO_REUSEADDR & TCP keepalive."""

    address_family = socket.AF_INET6
    allow_reuse_address = True
    daemon_threads = True

    def server_bind(self) -> None:
        try:
            self.socket.setsockopt(socket.IPPROTO_IPV6, socket.IPV6_V6ONLY, 0)
        except OSError:
            pass
        super().server_bind()

    def get_request(self):
        conn, addr = super().get_request()
        try:
            conn.setsockopt(socket.SOL_SOCKET, socket.SO_KEEPALIVE, 1)
            conn.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        except OSError:
            pass
        return conn, addr


class DaikokuIPv4Server(ThreadingHTTPServer):
    allow_reuse_address = True
    daemon_threads = True

    def get_request(self):
        conn, addr = super().get_request()
        try:
            conn.setsockopt(socket.SOL_SOCKET, socket.SO_KEEPALIVE, 1)
            conn.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        except OSError:
            pass
        return conn, addr


def main() -> None:
    load_dotenv(os.path.join(BASE_DIR, ".env"))
    parser = argparse.ArgumentParser(description="Run Daikoku local finance server")
    parser.add_argument("--host", default=os.environ.get("HOST", "::"))
    parser.add_argument("--port", type=int, default=int(os.environ.get("PORT", "8790")))
    parser.add_argument("--db", default=os.environ.get("DB_PATH", DEFAULT_DB_PATH))
    args = parser.parse_args()

    db = FinanceDB(args.db)
    scheduler = DailySummaryScheduler(db, args.port)
    scheduler.start()
    weekly_scheduler = WeeklyReportScheduler(db, args.port)
    weekly_scheduler.start()
    email_scheduler = EmailSyncScheduler(db, args.port)
    email_scheduler.start()
    plaid_scheduler = PlaidSyncScheduler(db)
    plaid_scheduler.start()

    handler_cls = make_handler(db, args.port)
    bind_host = args.host.strip()
    if bind_host in ("::", "0.0.0.0", ""):
        try:
            server = DaikokuDualStackServer(("::", args.port), handler_cls)
        except OSError:
            server = DaikokuIPv4Server(("0.0.0.0", args.port), handler_cls)
    elif ":" in bind_host:
        server = DaikokuDualStackServer((bind_host, args.port), handler_cls)
    else:
        server = DaikokuIPv4Server((bind_host, args.port), handler_cls)

    lan_ip = detect_lan_ip()
    ts_ip = detect_tailscale_ip()

    print("=" * 60)
    print("Daikoku is running!")
    print(f"  Mac browser:     http://127.0.0.1:{args.port}")
    if ts_ip:
        print(f"  Tailscale IP:    http://{ts_ip}:{args.port}")
    if lan_ip != "127.0.0.1":
        print(f"  Android (Wi-Fi): http://{lan_ip}:{args.port}")
    print(f"  SQLite database: {args.db}")
    print("=" * 60, flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\nShutting down Daikoku...")
    finally:
        scheduler.stop()
        weekly_scheduler.stop()
        email_scheduler.stop()
        plaid_scheduler.stop()
        server.server_close()


if __name__ == "__main__":
    main()
