"""SQLite persistence layer, schema initialization, auto-categorizer, and demo seeder."""

from contextlib import contextmanager
from datetime import date, datetime, timedelta
import json
import os
import random
import secrets
import sqlite3
import threading
from typing import Any, Dict, Iterator, List, Optional, Tuple


DEFAULT_DB_PATH = os.path.join(os.path.dirname(os.path.abspath(__file__)), "finance.db")

DEFAULT_BUDGETS = [
    ("Housing & Rent", 1550.0, "essential"),
    ("Utilities", 175.0, "essential"),
    ("Groceries", 420.0, "essential"),
    ("Transportation", 220.0, "essential"),
    ("Healthcare", 100.0, "essential"),
    ("Insurance", 140.0, "essential"),
    ("Dining Out", 240.0, "discretionary"),
    ("Delivery & Coffee", 110.0, "discretionary"),
    ("Shopping", 160.0, "discretionary"),
    ("Entertainment", 100.0, "discretionary"),
    ("Subscriptions", 65.0, "discretionary"),
    ("Travel & Rideshare", 80.0, "discretionary"),
    ("Personal Care", 60.0, "discretionary"),
    ("Other", 75.0, "discretionary"),
]

CATEGORY_KEYWORDS = {
    "Groceries": [
        "trader joe", "whole foods", "kroger", "safeway", "ralphs", "aldi", "costco",
        "walmart", "sprouts", "publix", "wegmans", "h-e-b", "heb", "market", "grocery", "target grocery",
    ],
    "Delivery & Coffee": [
        "doordash", "uber eats", "ubereats", "grubhub", "postmates", "instacart",
        "starbucks", "dunkin", "peet", "philz", "blue bottle", "coffee", "cafe", "boba", "dutch bros",
    ],
    "Dining Out": [
        "chipotle", "mcdonald", "chick-fil-a", "taco bell", "sweetgreen", "panera",
        "cava", "shake shack", "in-n-out", "panda express", "pizza", "sushi", "ramen",
        "grill", "bistro", "kitchen", "restaurant", "diner", "bar ", "pub", "tavern", "burger", "tacos",
    ],
    "Travel & Rideshare": [
        "uber", "lyft", "lime", "bird", "airbnb", "delta", "united", "american air", "southwest", "hotel",
    ],
    "Transportation": [
        "shell", "chevron", "exxon", "mobil", "bp ", "arco", "gas", "fuel", "metro",
        "bart", "mta", "transit", "parking", "fastrak", "ezpass", "autozone", "jiffy lube",
    ],
    "Subscriptions": [
        "netflix", "spotify", "hulu", "disney+", "apple.com/bill", "icloud", "youtube",
        "chatgpt", "openai", "claude", "amazon prime", "gym", "planet fitness", "equinox", "audible",
    ],
    "Shopping": [
        "amazon", "target", "best buy", "apple store", "nike", "zara", "uniqlo", "h&m",
        "nordstrom", "sephora", "ikea", "home depot", "lowe's", "etsy", "ebay", "clothing",
    ],
    "Utilities": [
        "pg&e", "pge", "edison", "coned", "comcast", "xfinity", "verizon", "at&t",
        "t-mobile", "spectrum", "electric", "water", "internet", "fiber", "gas bill",
    ],
    "Healthcare": [
        "cvs", "walgreens", "pharmacy", "dental", "doctor", "clinic", "hospital", "optometry", "copay",
    ],
    "Entertainment": [
        "amc", "regal", "cinema", "movie", "ticketmaster", "stubhub", "steam", "playstation",
        "xbox", "nintendo", "concert", "bowling", "arcade",
    ],
    "Housing & Rent": ["rent", "apartments", "lease", "property management", "landlord"],
    "Insurance": ["geico", "progressive", "state farm", "allstate", "lemonade", "insurance"],
    "Personal Care": ["barber", "salon", "haircut", "spa", "ulta", "laundry", "dry clean"],
}


def infer_category(text: str) -> str:
    """Infer a budget category from a merchant name or bank notification text."""
    lower = (text or "").lower()
    for category, keywords in CATEGORY_KEYWORDS.items():
        for kw in keywords:
            if kw in lower:
                return category
    return "Other"


class FinanceDB:
    def __init__(self, db_path: str = DEFAULT_DB_PATH):
        self.db_path = db_path
        self._cdc_cond = threading.Condition()
        self._change_gen = 0
        self._writes_since_prune = 0
        self.init_db()
        self.harden_permissions()

    def harden_permissions(self) -> None:
        """Restrict SQLite DB and WAL sidecars to owner-only (0600)."""
        for suffix in ("", "-wal", "-shm"):
            p = self.db_path + suffix
            if os.path.exists(p):
                try:
                    os.chmod(p, 0o600)
                except OSError:
                    pass

    def notify_change(self) -> int:
        """Bump monotonic change generation and wake any waiting SSE streams immediately."""
        with self._cdc_cond:
            self._change_gen += 1
            gen = self._change_gen
            self._cdc_cond.notify_all()
            return gen

    def change_generation(self) -> int:
        with self._cdc_cond:
            return self._change_gen

    def wait_for_change(self, seen_gen: int, timeout: float = 10.0) -> int:
        """Block until change_generation() > seen_gen or timeout expires."""
        with self._cdc_cond:
            if self._change_gen == seen_gen:
                self._cdc_cond.wait(timeout=max(0.05, timeout))
            return self._change_gen

    @contextmanager
    def _connect(self) -> Iterator[sqlite3.Connection]:
        conn = sqlite3.connect(self.db_path, timeout=15.0)
        conn.row_factory = sqlite3.Row
        conn.execute("PRAGMA journal_mode=WAL;")
        conn.execute("PRAGMA foreign_keys=ON;")
        changed = False
        try:
            with conn:
                yield conn
            changed = conn.total_changes > 0
        finally:
            conn.close()
        if changed:
            self.notify_change()
            self._writes_since_prune += 1
            if self._writes_since_prune >= 100:
                self._writes_since_prune = 0
                try:
                    self.prune_old_logs()
                except Exception:
                    pass

    def init_db(self) -> None:
        with self._connect() as conn:
            conn.executescript(
                """
                CREATE TABLE IF NOT EXISTS profile (
                    id INTEGER PRIMARY KEY CHECK (id = 1),
                    pay_type TEXT NOT NULL DEFAULT 'salary',
                    gross_annual REAL NOT NULL DEFAULT 78000,
                    hourly_rate REAL NOT NULL DEFAULT 37.5,
                    hours_per_week REAL NOT NULL DEFAULT 40,
                    pay_frequency TEXT NOT NULL DEFAULT 'biweekly',
                    filing_status TEXT NOT NULL DEFAULT 'single',
                    state TEXT NOT NULL DEFAULT 'CA',
                    local_tax_pct REAL NOT NULL DEFAULT 0.0,
                    retirement_401k_pct REAL NOT NULL DEFAULT 4.0,
                    health_insurance_per_paycheck REAL NOT NULL DEFAULT 85.0,
                    hsa_per_paycheck REAL NOT NULL DEFAULT 0.0,
                    other_pretax_per_paycheck REAL NOT NULL DEFAULT 0.0,
                    posttax_per_paycheck REAL NOT NULL DEFAULT 0.0,
                    target_city TEXT NOT NULL DEFAULT 'Austin, TX / Metro Area',
                    candidate_rent REAL NOT NULL DEFAULT 1550.0,
                    utilities_monthly REAL NOT NULL DEFAULT 175.0,
                    non_rent_essentials REAL NOT NULL DEFAULT 750.0,
                    extra_debt_payment REAL NOT NULL DEFAULT 400.0,
                    debt_strategy TEXT NOT NULL DEFAULT 'avalanche',
                    is_demo_data INTEGER NOT NULL DEFAULT 1,
                    updated_at TEXT NOT NULL
                );

                CREATE TABLE IF NOT EXISTS debts (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    name TEXT NOT NULL,
                    category TEXT NOT NULL DEFAULT 'Credit Card',
                    balance REAL NOT NULL,
                    apr REAL NOT NULL,
                    min_payment REAL NOT NULL,
                    due_day INTEGER NOT NULL DEFAULT 15,
                    created_at TEXT NOT NULL
                );

                CREATE TABLE IF NOT EXISTS budgets (
                    category TEXT PRIMARY KEY,
                    monthly_limit REAL NOT NULL,
                    kind TEXT NOT NULL DEFAULT 'discretionary'
                );

                CREATE TABLE IF NOT EXISTS transactions (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    date TEXT NOT NULL,
                    merchant TEXT NOT NULL,
                    category TEXT NOT NULL,
                    amount REAL NOT NULL,
                    tx_type TEXT NOT NULL DEFAULT 'expense',
                    source TEXT NOT NULL DEFAULT 'manual',
                    notes TEXT DEFAULT '',
                    created_at TEXT NOT NULL
                );

                CREATE INDEX IF NOT EXISTS idx_tx_date ON transactions(date DESC);
                CREATE INDEX IF NOT EXISTS idx_tx_category ON transactions(category);

                CREATE TABLE IF NOT EXISTS chat_messages (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    role TEXT NOT NULL,
                    content TEXT NOT NULL,
                    model TEXT DEFAULT '',
                    created_at TEXT NOT NULL
                );

                CREATE TABLE IF NOT EXISTS daily_summaries (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    summary_date TEXT NOT NULL,
                    content TEXT NOT NULL,
                    model TEXT DEFAULT '',
                    pushed_to_phone INTEGER NOT NULL DEFAULT 0,
                    created_at TEXT NOT NULL
                );

                CREATE TABLE IF NOT EXISTS weekly_reports (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    week_start TEXT NOT NULL,
                    week_end TEXT NOT NULL,
                    total_spent REAL NOT NULL DEFAULT 0.0,
                    baseline_weekly_avg REAL NOT NULL DEFAULT 0.0,
                    monthly_drift_dollars REAL NOT NULL DEFAULT 0.0,
                    debt_free_delay_months INTEGER NOT NULL DEFAULT 0,
                    extra_interest_cost REAL NOT NULL DEFAULT 0.0,
                    status TEXT NOT NULL DEFAULT 'on_track',
                    anomalies_json TEXT NOT NULL DEFAULT '[]',
                    categories_json TEXT NOT NULL DEFAULT '[]',
                    analysis_json TEXT NOT NULL DEFAULT '{}',
                    summary_text TEXT NOT NULL,
                    model TEXT DEFAULT '',
                    created_at TEXT NOT NULL,
                    UNIQUE(week_start, week_end)
                );

                CREATE TABLE IF NOT EXISTS notification_logs (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    channel TEXT NOT NULL,
                    title TEXT NOT NULL,
                    message TEXT NOT NULL,
                    priority TEXT NOT NULL DEFAULT 'default',
                    status TEXT NOT NULL,
                    error TEXT DEFAULT '',
                    created_at TEXT NOT NULL
                );

                CREATE TABLE IF NOT EXISTS settings (
                    key TEXT PRIMARY KEY,
                    value TEXT NOT NULL
                );

                CREATE TABLE IF NOT EXISTS processed_emails (
                    uid_key TEXT PRIMARY KEY,
                    subject TEXT NOT NULL,
                    sender TEXT NOT NULL,
                    kind TEXT NOT NULL,
                    parsed_summary TEXT NOT NULL,
                    processed_at TEXT NOT NULL
                );

                CREATE TABLE IF NOT EXISTS cdc_events (
                    seq INTEGER PRIMARY KEY AUTOINCREMENT,
                    table_name TEXT NOT NULL,
                    op TEXT NOT NULL,
                    record_id TEXT NOT NULL,
                    payload_json TEXT NOT NULL,
                    created_at TEXT NOT NULL DEFAULT (datetime('now'))
                );

                CREATE TRIGGER IF NOT EXISTS trg_cdc_tx_insert
                AFTER INSERT ON transactions
                BEGIN
                    INSERT INTO cdc_events (table_name, op, record_id, payload_json)
                    VALUES (
                        'transactions', 'INSERT', CAST(NEW.id AS TEXT),
                        json_object(
                            'id', NEW.id, 'date', NEW.date, 'merchant', NEW.merchant,
                            'category', NEW.category, 'amount', NEW.amount,
                            'tx_type', NEW.tx_type, 'source', NEW.source, 'notes', NEW.notes
                        )
                    );
                END;

                CREATE TRIGGER IF NOT EXISTS trg_cdc_tx_delete
                AFTER DELETE ON transactions
                BEGIN
                    INSERT INTO cdc_events (table_name, op, record_id, payload_json)
                    VALUES ('transactions', 'DELETE', CAST(OLD.id AS TEXT), json_object('id', OLD.id));
                END;

                CREATE TRIGGER IF NOT EXISTS trg_cdc_debt_insert
                AFTER INSERT ON debts
                BEGIN
                    INSERT INTO cdc_events (table_name, op, record_id, payload_json)
                    VALUES (
                        'debts', 'INSERT', CAST(NEW.id AS TEXT),
                        json_object(
                            'id', NEW.id, 'name', NEW.name, 'category', NEW.category,
                            'balance', NEW.balance, 'apr', NEW.apr, 'min_payment', NEW.min_payment
                        )
                    );
                END;

                CREATE TRIGGER IF NOT EXISTS trg_cdc_debt_update
                AFTER UPDATE ON debts
                BEGIN
                    INSERT INTO cdc_events (table_name, op, record_id, payload_json)
                    VALUES (
                        'debts', 'UPDATE', CAST(NEW.id AS TEXT),
                        json_object(
                            'id', NEW.id, 'name', NEW.name, 'category', NEW.category,
                            'balance', NEW.balance, 'apr', NEW.apr, 'min_payment', NEW.min_payment
                        )
                    );
                END;

                CREATE TRIGGER IF NOT EXISTS trg_cdc_budget_upsert
                AFTER INSERT ON budgets
                BEGIN
                    INSERT INTO cdc_events (table_name, op, record_id, payload_json)
                    VALUES (
                        'budgets', 'UPSERT', NEW.category,
                        json_object('category', NEW.category, 'monthly_limit', NEW.monthly_limit, 'kind', NEW.kind)
                    );
                END;

                CREATE TRIGGER IF NOT EXISTS trg_cdc_budget_update
                AFTER UPDATE ON budgets
                BEGIN
                    INSERT INTO cdc_events (table_name, op, record_id, payload_json)
                    VALUES (
                        'budgets', 'UPSERT', NEW.category,
                        json_object('category', NEW.category, 'monthly_limit', NEW.monthly_limit, 'kind', NEW.kind)
                    );
                END;

                CREATE TRIGGER IF NOT EXISTS trg_cdc_chat_insert
                AFTER INSERT ON chat_messages
                BEGIN
                    INSERT INTO cdc_events (table_name, op, record_id, payload_json)
                    VALUES (
                        'chat_messages', 'INSERT', CAST(NEW.id AS TEXT),
                        json_object(
                            'id', NEW.id, 'role', NEW.role, 'content', NEW.content,
                            'model', NEW.model, 'created_at', NEW.created_at,
                            'artifacts_json', COALESCE(NEW.artifacts_json, '')
                        )
                    );
                END;

                CREATE TABLE IF NOT EXISTS plaid_items (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    institution_name TEXT NOT NULL,
                    item_type TEXT NOT NULL DEFAULT 'bank',
                    access_token TEXT NOT NULL UNIQUE,
                    cursor TEXT NOT NULL DEFAULT '',
                    last_synced TEXT NOT NULL DEFAULT '',
                    created_at TEXT NOT NULL
                );

                CREATE TABLE IF NOT EXISTS investments (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    account_name TEXT NOT NULL,
                    institution_name TEXT NOT NULL DEFAULT '',
                    account_type TEXT NOT NULL DEFAULT 'brokerage',
                    balance REAL NOT NULL DEFAULT 0.0,
                    cost_basis REAL NOT NULL DEFAULT 0.0,
                    holdings_count INTEGER NOT NULL DEFAULT 0,
                    updated_at TEXT NOT NULL
                );

                CREATE TABLE IF NOT EXISTS pending_actions (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    action TEXT NOT NULL,
                    summary TEXT NOT NULL,
                    payload_json TEXT NOT NULL,
                    status TEXT NOT NULL DEFAULT 'pending',
                    result_json TEXT NOT NULL DEFAULT '',
                    created_at TEXT NOT NULL,
                    resolved_at TEXT NOT NULL DEFAULT ''
                );

                CREATE TRIGGER IF NOT EXISTS trg_cdc_pending_action_insert
                AFTER INSERT ON pending_actions
                BEGIN
                    INSERT INTO cdc_events (table_name, op, record_id, payload_json)
                    VALUES (
                        'pending_actions', 'INSERT', CAST(NEW.id AS TEXT),
                        json_object(
                            'id', NEW.id, 'action', NEW.action, 'summary', NEW.summary,
                            'payload_json', NEW.payload_json, 'status', NEW.status,
                            'result_json', NEW.result_json, 'created_at', NEW.created_at
                        )
                    );
                END;

                CREATE TRIGGER IF NOT EXISTS trg_cdc_pending_action_update
                AFTER UPDATE ON pending_actions
                BEGIN
                    INSERT INTO cdc_events (table_name, op, record_id, payload_json)
                    VALUES (
                        'pending_actions', 'UPDATE', CAST(NEW.id AS TEXT),
                        json_object(
                            'id', NEW.id, 'action', NEW.action, 'summary', NEW.summary,
                            'payload_json', NEW.payload_json, 'status', NEW.status,
                            'result_json', NEW.result_json, 'resolved_at', NEW.resolved_at
                        )
                    );
                END;

                CREATE TRIGGER IF NOT EXISTS trg_cdc_debt_delete
                AFTER DELETE ON debts
                BEGIN
                    INSERT INTO cdc_events (table_name, op, record_id, payload_json)
                    VALUES ('debts', 'DELETE', CAST(OLD.id AS TEXT), json_object('id', OLD.id, 'name', OLD.name));
                END;

                CREATE TRIGGER IF NOT EXISTS trg_cdc_tx_update
                AFTER UPDATE ON transactions
                BEGIN
                    INSERT INTO cdc_events (table_name, op, record_id, payload_json)
                    VALUES (
                        'transactions', 'UPDATE', CAST(NEW.id AS TEXT),
                        json_object(
                            'id', NEW.id, 'date', NEW.date, 'merchant', NEW.merchant,
                            'category', NEW.category, 'amount', NEW.amount,
                            'tx_type', NEW.tx_type, 'source', NEW.source, 'notes', NEW.notes
                        )
                    );
                END;

                CREATE TRIGGER IF NOT EXISTS trg_cdc_budget_delete
                AFTER DELETE ON budgets
                BEGIN
                    INSERT INTO cdc_events (table_name, op, record_id, payload_json)
                    VALUES ('budgets', 'DELETE', OLD.category, json_object('category', OLD.category));
                END;

                CREATE TRIGGER IF NOT EXISTS trg_cdc_weekly_report_insert
                AFTER INSERT ON weekly_reports
                BEGIN
                    INSERT INTO cdc_events (table_name, op, record_id, payload_json)
                    VALUES ('weekly_reports', 'INSERT', CAST(NEW.id AS TEXT), json_object('week_start', NEW.week_start, 'week_end', NEW.week_end, 'status', NEW.status));
                END;

                CREATE TRIGGER IF NOT EXISTS trg_cdc_weekly_report_update
                AFTER UPDATE ON weekly_reports
                BEGIN
                    INSERT INTO cdc_events (table_name, op, record_id, payload_json)
                    VALUES ('weekly_reports', 'UPDATE', CAST(NEW.id AS TEXT), json_object('week_start', NEW.week_start, 'week_end', NEW.week_end, 'status', NEW.status));
                END;

                CREATE TABLE IF NOT EXISTS chat_threads (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    title TEXT NOT NULL DEFAULT 'New Chat',
                    created_at TEXT NOT NULL,
                    updated_at TEXT NOT NULL
                );

                CREATE TRIGGER IF NOT EXISTS trg_cdc_chat_thread_insert
                AFTER INSERT ON chat_threads
                BEGIN
                    INSERT INTO cdc_events (table_name, op, record_id, payload_json)
                    VALUES ('chat_threads', 'INSERT', CAST(NEW.id AS TEXT), json_object('id', NEW.id, 'title', NEW.title));
                END;

                CREATE TRIGGER IF NOT EXISTS trg_cdc_chat_thread_update
                AFTER UPDATE ON chat_threads
                BEGIN
                    INSERT INTO cdc_events (table_name, op, record_id, payload_json)
                    VALUES ('chat_threads', 'UPDATE', CAST(NEW.id AS TEXT), json_object('id', NEW.id, 'title', NEW.title));
                END;

                CREATE TRIGGER IF NOT EXISTS trg_cdc_chat_thread_delete
                AFTER DELETE ON chat_threads
                BEGIN
                    INSERT INTO cdc_events (table_name, op, record_id, payload_json)
                    VALUES ('chat_threads', 'DELETE', CAST(OLD.id AS TEXT), json_object('id', OLD.id));
                END;

                CREATE TABLE IF NOT EXISTS debt_payments (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    debt_id INTEGER NOT NULL,
                    card_last4 TEXT NOT NULL DEFAULT '',
                    amount REAL NOT NULL,
                    payment_date TEXT NOT NULL,
                    status TEXT NOT NULL DEFAULT 'pending',
                    source TEXT NOT NULL DEFAULT 'email',
                    email_message_id TEXT NOT NULL DEFAULT '',
                    plaid_tx_id TEXT NOT NULL DEFAULT '',
                    pre_payment_balance REAL NOT NULL DEFAULT 0.0,
                    notes TEXT NOT NULL DEFAULT '',
                    created_at TEXT NOT NULL,
                    settled_at TEXT NOT NULL DEFAULT ''
                );

                CREATE INDEX IF NOT EXISTS idx_debt_payments_debt_status ON debt_payments(debt_id, status);
                CREATE INDEX IF NOT EXISTS idx_pending_status ON pending_actions(status);
                CREATE INDEX IF NOT EXISTS idx_tx_date_amt ON transactions(date, amount);
                """
            )

            # Auto-migrate debts.plaid_balance (stores raw Plaid-reported balance separately from pending-adjusted balance)
            debt_cols = {r["name"] for r in conn.execute("PRAGMA table_info(debts)").fetchall()}
            if "plaid_balance" not in debt_cols:
                conn.execute("ALTER TABLE debts ADD COLUMN plaid_balance REAL")

            # Auto-migrate chat_messages.artifacts_json & chat_messages.thread_id
            cols = {r["name"] for r in conn.execute("PRAGMA table_info(chat_messages)").fetchall()}
            if "artifacts_json" not in cols:
                conn.execute("ALTER TABLE chat_messages ADD COLUMN artifacts_json TEXT NOT NULL DEFAULT ''")
            if "thread_id" not in cols:
                conn.execute("ALTER TABLE chat_messages ADD COLUMN thread_id INTEGER NOT NULL DEFAULT 1")
            conn.execute("CREATE INDEX IF NOT EXISTS idx_chat_thread ON chat_messages(thread_id, id)")

            # Ensure at least one chat thread exists so legacy messages stay in Main Chat (#1)
            t_cnt = conn.execute("SELECT COUNT(*) AS c FROM chat_threads").fetchone()["c"]
            if t_cnt == 0:
                now_ts = datetime.now().isoformat(timespec="seconds")
                conn.execute(
                    "INSERT INTO chat_threads (id, title, created_at, updated_at) VALUES (1, 'Main Chat', ?, ?)",
                    (now_ts, now_ts),
                )

            # Auto-migrate legacy single plaid_access_token into plaid_items
            tok_row = conn.execute("SELECT value FROM settings WHERE key = 'plaid_access_token'").fetchone()
            if tok_row and (tok_row["value"] or "").strip():
                inst_row = conn.execute("SELECT value FROM settings WHERE key = 'plaid_institution_name'").fetchone()
                cur_row = conn.execute("SELECT value FROM settings WHERE key = 'plaid_cursor'").fetchone()
                conn.execute(
                    """
                    INSERT OR IGNORE INTO plaid_items (institution_name, item_type, access_token, cursor, last_synced, created_at)
                    VALUES (?, 'bank', ?, ?, '', ?)
                    """,
                    (
                        (inst_row["value"] if inst_row and inst_row["value"] else "Chase"),
                        tok_row["value"].strip(),
                        (cur_row["value"] if cur_row and cur_row["value"] else ""),
                        datetime.now().isoformat(timespec="seconds"),
                    ),
                )

            # Ensure singleton profile exists
            row = conn.execute("SELECT id FROM profile WHERE id = 1").fetchone()
            if not row:
                self._seed_demo_data(conn)

            # Ensure webhook secret & default settings exist
            default_settings = {
                "gemini_api_key": os.environ.get("GEMINI_API_KEY", ""),
                "gemini_model": "gemini-3-flash-preview",
                "gemini_thinking_level": "LOW",
                "ntfy_enabled": "0",
                "ntfy_server": "https://ntfy.sh",
                "ntfy_topic": os.environ.get("NTFY_TOPIC", f"budgetpilot-{secrets.token_hex(4)}"),
                "ntfy_alert_mode": "every_purchase",
                "daily_summary_enabled": "1",
                "daily_summary_time": "20:00",
                "webhook_token": secrets.token_urlsafe(18),
                "plaid_env": "production",
                "plaid_client_id": "",
                "plaid_secret": "",
                "plaid_access_token": "",
                "plaid_link_token": "",
                "plaid_cursor": "",
                "plaid_institution_name": "",
                "plaid_poll_minutes": "15",
                "email_enabled": "0",
                "email_imap_host": "imap.gmail.com",
                "email_imap_port": "993",
                "email_username": "",
                "email_password": "",
                "email_folder": "INBOX",
                "email_poll_minutes": "5",
                "email_lookback_days": "7",
                "email_sender_filter": "chase,americanexpress,amex,capitalone,bankofamerica,citi,discover,wellsfargo,alerts",
            }
            for k, v in default_settings.items():
                conn.execute(
                    "INSERT OR IGNORE INTO settings (key, value) VALUES (?, ?)", (k, v)
                )

    def _seed_demo_data(self, conn: sqlite3.Connection) -> None:
        now = datetime.now().isoformat(timespec="seconds")
        conn.execute(
            """
            INSERT OR REPLACE INTO profile (
                id, pay_type, gross_annual, hourly_rate, hours_per_week, pay_frequency,
                filing_status, state, local_tax_pct, retirement_401k_pct,
                health_insurance_per_paycheck, hsa_per_paycheck, other_pretax_per_paycheck,
                posttax_per_paycheck, target_city, candidate_rent, utilities_monthly,
                non_rent_essentials, extra_debt_payment, debt_strategy, is_demo_data, updated_at
            ) VALUES (
                1, 'salary', 78000, 37.5, 40, 'biweekly',
                'single', 'CA', 0.0, 4.0,
                85.0, 0.0, 0.0,
                0.0, 'Los Angeles / Metro (Demo)', 1550.0, 175.0,
                740.0, 450.0, 'avalanche', 1, ?
            )
            """,
            (now,),
        )

        conn.execute("DELETE FROM budgets")
        conn.executemany(
            "INSERT INTO budgets (category, monthly_limit, kind) VALUES (?, ?, ?)",
            DEFAULT_BUDGETS,
        )

        conn.execute("DELETE FROM debts")
        demo_debts = [
            ("Chase Sapphire Card", "Credit Card", 7850.0, 24.99, 235.0, 14, now),
            ("Amex Everyday Card", "Credit Card", 4300.0, 22.49, 130.0, 21, now),
            ("Personal Consolidation Loan", "Personal Loan", 6400.0, 12.90, 210.0, 5, now),
            ("Auto Loan", "Auto Loan", 9200.0, 6.80, 295.0, 28, now),
        ]
        conn.executemany(
            """
            INSERT INTO debts (name, category, balance, apr, min_payment, due_day, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            """,
            demo_debts,
        )

        # Generate deterministic 45-day realistic spending history up to today
        # with realistic weekend dining/delivery spikes & post-payday shopping
        conn.execute("DELETE FROM transactions")
        rng = random.Random(42)
        today = date.today()
        tx_rows = []

        for offset in range(44, -1, -1):
            d = today - timedelta(days=offset)
            d_str = d.isoformat()
            is_wk = d.weekday() in (4, 5, 6)
            is_payday_win = 1 <= d.day <= 3 or 15 <= d.day <= 17

            # Fixed monthly bills on early days of month
            if d.day == 1:
                tx_rows.append((d_str, "Sample Utilities & Internet", "Utilities", 168.50, "expense", "demo", "Monthly bill", now))
                tx_rows.append((d_str, "GEICO Auto & Renters", "Insurance", 138.00, "expense", "demo", "Monthly policy", now))
            if d.day == 5:
                tx_rows.append((d_str, "Spotify + Netflix + Cloud", "Subscriptions", 48.97, "expense", "demo", "Recurring subs", now))
            if d.day == 18:
                tx_rows.append((d_str, "Gym Membership", "Subscriptions", 39.99, "expense", "demo", "Recurring", now))

            # Groceries roughly every 5 days
            if offset % 5 == 1:
                amt = round(rng.uniform(52.0, 96.0), 2)
                merch = rng.choice(["Trader Joe's", "Ralphs Grocery", "Aldi Market", "Sprouts"])
                tx_rows.append((d_str, merch, "Groceries", amt, "expense", "demo", "", now))

            # Gas/Transit every ~7 days
            if offset % 7 == 2:
                amt = round(rng.uniform(38.0, 58.0), 2)
                tx_rows.append((d_str, rng.choice(["Shell Gas", "Chevron", "Metro Transit"]), "Transportation", amt, "expense", "demo", "", now))

            # Coffee/Delivery frequently
            if rng.random() < (0.58 if is_wk else 0.38):
                is_deliv = rng.random() < (0.55 if is_wk else 0.28)
                if is_deliv:
                    amt = round(rng.uniform(22.0, 39.0), 2)
                    merch = rng.choice(["DoorDash", "Uber Eats", "Grubhub"])
                else:
                    amt = round(rng.uniform(5.75, 9.50), 2)
                    merch = rng.choice(["Starbucks", "Local Coffee Roasters", "Philz Coffee"])
                tx_rows.append((d_str, merch, "Delivery & Coffee", amt, "expense", "demo", "", now))

            # Dining out — clearly elevated on weekends!
            if rng.random() < (0.78 if is_wk else 0.28):
                amt = round(rng.uniform(28.0, 68.0) if is_wk else rng.uniform(13.5, 22.0), 2)
                merch = rng.choice(["Chipotle", "Local Ramen Bar", "Taco Spot", "Sweetgreen", "Neighborhood Bistro", "Sushi House"])
                tx_rows.append((d_str, merch, "Dining Out", amt, "expense", "demo", "", now))

            # Post-payday shopping surges
            if is_payday_win and rng.random() < 0.65:
                amt = round(rng.uniform(42.0, 118.0), 2)
                merch = rng.choice(["Amazon Marketplace", "Target", "Best Buy", "Uniqlo"])
                tx_rows.append((d_str, merch, "Shopping", amt, "expense", "demo", "Impulse purchase", now))
            elif rng.random() < 0.14:
                amt = round(rng.uniform(16.0, 44.0), 2)
                tx_rows.append((d_str, rng.choice(["Amazon", "Target"]), "Shopping", amt, "expense", "demo", "", now))

            # Occasional rideshare / entertainment on weekends
            if is_wk and rng.random() < 0.25:
                cat = rng.choice(["Travel & Rideshare", "Entertainment"])
                merch = "Uber Trip" if cat == "Travel & Rideshare" else rng.choice(["AMC Theatres", "Bowling Night", "Concert Bar"])
                amt = round(rng.uniform(18.0, 42.0), 2)
                tx_rows.append((d_str, merch, cat, amt, "expense", "demo", "", now))

        conn.executemany(
            """
            INSERT INTO transactions (date, merchant, category, amount, tx_type, source, notes, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            """,
            tx_rows,
        )

    def reset_to_demo(self) -> None:
        with self._connect() as conn:
            self._seed_demo_data(conn)
            conn.execute("DELETE FROM chat_messages")
            conn.execute("DELETE FROM daily_summaries")

    def wipe_demo_for_fresh_start(self) -> None:
        """Clear sample transactions & debts while keeping category budget templates."""
        now = datetime.now().isoformat(timespec="seconds")
        with self._connect() as conn:
            conn.execute("DELETE FROM transactions")
            conn.execute("DELETE FROM debts")
            conn.execute("DELETE FROM chat_messages")
            conn.execute("DELETE FROM daily_summaries")
            conn.execute(
                "UPDATE profile SET is_demo_data = 0, target_city = '', updated_at = ? WHERE id = 1",
                (now,),
            )

    # ------------------------------------------------------------------
    # Profile
    # ------------------------------------------------------------------
    def get_profile(self) -> Dict[str, Any]:
        with self._connect() as conn:
            row = conn.execute("SELECT * FROM profile WHERE id = 1").fetchone()
            return dict(row) if row else {}

    def update_profile(self, data: Dict[str, Any]) -> Dict[str, Any]:
        allowed = {
            "pay_type",
            "gross_annual",
            "hourly_rate",
            "hours_per_week",
            "pay_frequency",
            "filing_status",
            "state",
            "local_tax_pct",
            "retirement_401k_pct",
            "health_insurance_per_paycheck",
            "hsa_per_paycheck",
            "other_pretax_per_paycheck",
            "posttax_per_paycheck",
            "target_city",
            "candidate_rent",
            "utilities_monthly",
            "non_rent_essentials",
            "extra_debt_payment",
            "debt_strategy",
            "is_demo_data",
        }
        updates = {k: v for k, v in data.items() if k in allowed}
        if not updates:
            return self.get_profile()

        # Once user saves their own profile, mark is_demo_data=0 unless explicitly set
        if "is_demo_data" not in updates:
            updates["is_demo_data"] = 0
        updates["updated_at"] = datetime.now().isoformat(timespec="seconds")

        # Keep Housing & Rent and Utilities budgets synced if updated
        set_clause = ", ".join(f"{k} = ?" for k in updates.keys())
        values = list(updates.values())
        with self._connect() as conn:
            conn.execute(f"UPDATE profile SET {set_clause} WHERE id = 1", values)
            if "candidate_rent" in updates:
                conn.execute(
                    "UPDATE budgets SET monthly_limit = ? WHERE category = 'Housing & Rent'",
                    (float(updates["candidate_rent"]),),
                )
            if "utilities_monthly" in updates:
                conn.execute(
                    "UPDATE budgets SET monthly_limit = ? WHERE category = 'Utilities'",
                    (float(updates["utilities_monthly"]),),
                )
        return self.get_profile()

    # ------------------------------------------------------------------
    # Debts
    # ------------------------------------------------------------------
    def list_debts(self) -> List[Dict[str, Any]]:
        with self._connect() as conn:
            rows = conn.execute("SELECT * FROM debts ORDER BY apr DESC, balance ASC").fetchall()
            return [dict(r) for r in rows]

    def add_debt(self, data: Dict[str, Any]) -> Dict[str, Any]:
        now = datetime.now().isoformat(timespec="seconds")
        with self._connect() as conn:
            cur = conn.execute(
                """
                INSERT INTO debts (name, category, balance, apr, min_payment, due_day, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    str(data.get("name", "Debt")).strip() or "Debt",
                    str(data.get("category", "Credit Card")).strip() or "Credit Card",
                    max(0.0, float(data.get("balance") or 0.0)),
                    max(0.0, float(data.get("apr") or 0.0)),
                    max(0.0, float(data.get("min_payment") or 0.0)),
                    max(1, min(31, int(data.get("due_day") or 15))),
                    now,
                ),
            )
            conn.execute("UPDATE profile SET is_demo_data = 0 WHERE id = 1")
            row = conn.execute("SELECT * FROM debts WHERE id = ?", (cur.lastrowid,)).fetchone()
            return dict(row)

    def update_debt(self, debt_id: int, data: Dict[str, Any]) -> Optional[Dict[str, Any]]:
        allowed = {"name", "category", "balance", "plaid_balance", "apr", "min_payment", "due_day"}
        updates = {k: v for k, v in data.items() if k in allowed}
        if not updates:
            return None
        set_clause = ", ".join(f"{k} = ?" for k in updates.keys())
        values = list(updates.values()) + [debt_id]
        with self._connect() as conn:
            conn.execute(f"UPDATE debts SET {set_clause} WHERE id = ?", values)
            row = conn.execute("SELECT * FROM debts WHERE id = ?", (debt_id,)).fetchone()
            return dict(row) if row else None

    def delete_debt(self, debt_id: int) -> bool:
        with self._connect() as conn:
            conn.execute("DELETE FROM debt_payments WHERE debt_id = ?", (debt_id,))
            cur = conn.execute("DELETE FROM debts WHERE id = ?", (debt_id,))
            return cur.rowcount > 0

    # ------------------------------------------------------------------
    # Debt Payments & Pending-vs-Settled Reconciliation (Zero Double-Count)
    # ------------------------------------------------------------------
    def list_debt_payments(
        self,
        limit: int = 40,
        status: Optional[str] = None,
        debt_id: Optional[int] = None,
    ) -> List[Dict[str, Any]]:
        clauses = []
        params: List[Any] = []
        if status:
            clauses.append("p.status = ?")
            params.append(status)
        if debt_id is not None:
            clauses.append("p.debt_id = ?")
            params.append(int(debt_id))
        where = f"WHERE {' AND '.join(clauses)}" if clauses else ""
        params.append(limit)
        with self._connect() as conn:
            rows = conn.execute(
                f"""
                SELECT p.*, COALESCE(d.name, '') AS debt_name
                FROM debt_payments p
                LEFT JOIN debts d ON d.id = p.debt_id
                {where}
                ORDER BY p.payment_date DESC, p.id DESC
                LIMIT ?
                """,
                params,
            ).fetchall()
            return [dict(r) for r in rows]

    def record_pending_debt_payment(
        self,
        debt_id: int,
        amount: float,
        payment_date: str,
        card_last4: str = "",
        source: str = "email",
        email_message_id: str = "",
        notes: str = "",
    ) -> Tuple[Optional[Dict[str, Any]], bool]:
        """Record a debt payment immediately (e.g. from Chase email) without ever double-counting.

        Returns (payment_row, created_new).
        - Deduplicates by email_message_id AND by (debt_id, amount ±$0.05, date ±7 days)
          so 'Payment scheduled' + 'Payment posted' emails or already-settled Plaid payments
          never subtract twice.
        - Stores raw plaid_balance on debts and sets effective balance = max(0, plaid_balance - pending_sum).
        """
        amt = round(abs(float(amount or 0.0)), 2)
        if amt <= 0.01:
            return None, False
        pdate = str(payment_date or date.today().isoformat())[:10]
        try:
            dt = date.fromisoformat(pdate)
        except Exception:
            dt = date.today()
            pdate = dt.isoformat()
        lo = (dt - timedelta(days=7)).isoformat()
        hi = (dt + timedelta(days=7)).isoformat()
        now = datetime.now().isoformat(timespec="seconds")

        with self._connect() as conn:
            debt = conn.execute("SELECT * FROM debts WHERE id = ?", (int(debt_id),)).fetchone()
            if not debt:
                return None, False

            if email_message_id:
                existing_mid = conn.execute(
                    "SELECT * FROM debt_payments WHERE email_message_id = ? LIMIT 1",
                    (email_message_id,),
                ).fetchone()
                if existing_mid:
                    return dict(existing_mid), False

            # Dedup against ANY pending or settled payment of the same amount on this debt within ±7 days
            existing_dup = conn.execute(
                """
                SELECT * FROM debt_payments
                WHERE debt_id = ? AND ABS(amount - ?) <= 0.05 AND payment_date BETWEEN ? AND ?
                ORDER BY id DESC LIMIT 1
                """,
                (int(debt_id), amt, lo, hi),
            ).fetchone()
            if existing_dup:
                return dict(existing_dup), False

            raw_plaid = debt["plaid_balance"]
            if raw_plaid is None:
                # First pending payment since last Plaid sync: snapshot current balance as raw Plaid baseline
                raw_plaid = float(debt["balance"] or 0.0)
                conn.execute("UPDATE debts SET plaid_balance = ? WHERE id = ?", (round(raw_plaid, 2), int(debt_id)))
            else:
                raw_plaid = float(raw_plaid)

            cur = conn.execute(
                """
                INSERT INTO debt_payments (
                    debt_id, card_last4, amount, payment_date, status, source,
                    email_message_id, plaid_tx_id, pre_payment_balance, notes, created_at, settled_at
                ) VALUES (?, ?, ?, ?, 'pending', ?, ?, '', ?, ?, ?, '')
                """,
                (
                    int(debt_id),
                    card_last4[:8],
                    amt,
                    pdate,
                    source,
                    email_message_id[:200],
                    round(raw_plaid, 2),
                    notes[:240],
                    now,
                ),
            )
            pending_sum = float(
                conn.execute(
                    "SELECT COALESCE(SUM(amount), 0.0) AS s FROM debt_payments WHERE debt_id = ? AND status = 'pending'",
                    (int(debt_id),),
                ).fetchone()["s"]
                or 0.0
            )
            eff_bal = round(max(0.0, raw_plaid - pending_sum), 2)
            conn.execute("UPDATE debts SET balance = ? WHERE id = ?", (eff_bal, int(debt_id)))
            conn.execute(
                "INSERT INTO cdc_events (table_name, op, record_id, payload_json) VALUES ('debt_payments', 'INSERT', ?, ?)",
                (str(cur.lastrowid), json.dumps({"debt_id": int(debt_id), "amount": amt, "status": "pending"})),
            )
            row = conn.execute("SELECT * FROM debt_payments WHERE id = ?", (cur.lastrowid,)).fetchone()
            return dict(row), True

    def reconcile_plaid_debt_balance(
        self,
        debt_id: int,
        plaid_bal: float,
        category: Optional[str] = None,
        apr: Optional[float] = None,
        min_payment: Optional[float] = None,
    ) -> Optional[Dict[str, Any]]:
        """Update a debt from Plaid/API balance while reconciling any pending email payments.

        - If Plaid's balance has NOT yet dropped by the pending payment amount, preserves the
          pending deduction so hourly Plaid syncs never erase an in-flight payment.
        - Once Plaid's balance drops to reflect the payment (or >10 days pass), marks the pending
          payment as 'settled' so it is NEVER double-counted.
        """
        raw_bal = round(max(0.0, float(plaid_bal or 0.0)), 2)
        now = datetime.now().isoformat(timespec="seconds")
        expire_cutoff = (date.today() - timedelta(days=10)).isoformat()

        with self._connect() as conn:
            debt = conn.execute("SELECT * FROM debts WHERE id = ?", (int(debt_id),)).fetchone()
            if not debt:
                return None

            pending_rows = conn.execute(
                "SELECT * FROM debt_payments WHERE debt_id = ? AND status = 'pending' ORDER BY payment_date ASC, id ASC",
                (int(debt_id),),
            ).fetchall()

            # 1. Auto-settle stale pending payments older than 10 days
            active_pending = []
            for p in pending_rows:
                if str(p["payment_date"] or "") < expire_cutoff:
                    conn.execute(
                        "UPDATE debt_payments SET status = 'settled', settled_at = ?, notes = notes || ' • Expired/settled' WHERE id = ?",
                        (now, int(p["id"])),
                    )
                else:
                    active_pending.append(p)

            # 2. Check if Plaid's new raw balance has dropped enough to absorb pending payment(s)
            if active_pending:
                baseline = max(float(p["pre_payment_balance"] or 0.0) for p in active_pending)
                remaining_drop = max(0.0, baseline - raw_bal)
                still_pending_sum = 0.0
                for p in active_pending:
                    p_amt = float(p["amount"] or 0.0)
                    # Allow up to 15% new purchases accrued on the card while the payment settled
                    if remaining_drop >= p_amt * 0.85 and p_amt > 0.0:
                        conn.execute(
                            "UPDATE debt_payments SET status = 'settled', settled_at = ?, notes = notes || ' • Settled via Plaid' WHERE id = ?",
                            (now, int(p["id"])),
                        )
                        remaining_drop = max(0.0, remaining_drop - p_amt)
                    else:
                        still_pending_sum += p_amt
            else:
                still_pending_sum = 0.0

            eff_bal = round(max(0.0, raw_bal - still_pending_sum), 2)
            updates: Dict[str, Any] = {"plaid_balance": raw_bal, "balance": eff_bal}
            if category is not None:
                updates["category"] = category
            if apr is not None:
                updates["apr"] = apr
            if min_payment is not None:
                updates["min_payment"] = min_payment

            set_clause = ", ".join(f"{k} = ?" for k in updates.keys())
            conn.execute(f"UPDATE debts SET {set_clause} WHERE id = ?", list(updates.values()) + [int(debt_id)])
            row = conn.execute("SELECT * FROM debts WHERE id = ?", (int(debt_id),)).fetchone()
            return dict(row) if row else None

    def reconcile_plaid_payment_tx(
        self,
        debt_id: int,
        amount: float,
        payment_date: str,
        plaid_tx_id: str,
        merchant: str = "Card Payment",
    ) -> bool:
        """Reconcile a posted payment credit from Plaid /transactions/sync with pending email payments."""
        amt = round(abs(float(amount or 0.0)), 2)
        if amt <= 0.01:
            return False
        pdate = str(payment_date or date.today().isoformat())[:10]
        try:
            dt = date.fromisoformat(pdate)
        except Exception:
            dt = date.today()
            pdate = dt.isoformat()
        lo = (dt - timedelta(days=10)).isoformat()
        hi = (dt + timedelta(days=10)).isoformat()
        now = datetime.now().isoformat(timespec="seconds")

        with self._connect() as conn:
            if plaid_tx_id:
                seen = conn.execute(
                    "SELECT id FROM debt_payments WHERE plaid_tx_id = ? LIMIT 1",
                    (plaid_tx_id,),
                ).fetchone()
                if seen:
                    return False

            # Match existing pending email payment of the same amount within ±10 days
            pend = conn.execute(
                """
                SELECT * FROM debt_payments
                WHERE debt_id = ? AND status = 'pending' AND ABS(amount - ?) <= 0.05
                  AND payment_date BETWEEN ? AND ?
                ORDER BY id ASC LIMIT 1
                """,
                (int(debt_id), amt, lo, hi),
            ).fetchone()
            if pend:
                conn.execute(
                    """
                    UPDATE debt_payments
                    SET status = 'settled', plaid_tx_id = ?, settled_at = ?,
                        notes = CASE WHEN notes = '' THEN ? ELSE notes || ' • Matched Plaid tx' END
                    WHERE id = ?
                    """,
                    (plaid_tx_id[:120], now, merchant[:120], int(pend["id"])),
                )
                # Recompute effective balance from plaid_balance minus any OTHER still-pending payments
                debt = conn.execute("SELECT balance, plaid_balance FROM debts WHERE id = ?", (int(debt_id),)).fetchone()
                if debt and debt["plaid_balance"] is not None:
                    other_pending = float(
                        conn.execute(
                            "SELECT COALESCE(SUM(amount), 0.0) AS s FROM debt_payments WHERE debt_id = ? AND status = 'pending'",
                            (int(debt_id),),
                        ).fetchone()["s"]
                        or 0.0
                    )
                    # Only raise/adjust if plaid_balance already reflects the drop (prevent brief bounce-back if tx posted before balance refreshed)
                    raw_plaid = float(debt["plaid_balance"])
                    pre_bal = float(pend["pre_payment_balance"] or raw_plaid)
                    if raw_plaid <= pre_bal - amt * 0.5:
                        eff_bal = round(max(0.0, raw_plaid - other_pending), 2)
                        conn.execute("UPDATE debts SET balance = ? WHERE id = ?", (eff_bal, int(debt_id)))
                return True

            # No matching pending email payment -> record settled Plaid payment history (balance already reflects it)
            conn.execute(
                """
                INSERT INTO debt_payments (
                    debt_id, card_last4, amount, payment_date, status, source,
                    email_message_id, plaid_tx_id, pre_payment_balance, notes, created_at, settled_at
                ) VALUES (?, '', ?, ?, 'settled', 'plaid', '', ?, 0.0, ?, ?, ?)
                """,
                (int(debt_id), amt, pdate, plaid_tx_id[:120], merchant[:160], now, now),
            )
            return True

    # ------------------------------------------------------------------
    # Budgets
    # ------------------------------------------------------------------
    def list_budgets(self) -> List[Dict[str, Any]]:
        with self._connect() as conn:
            rows = conn.execute(
                "SELECT * FROM budgets ORDER BY kind DESC, monthly_limit DESC"
            ).fetchall()
            return [dict(r) for r in rows]

    def upsert_budget(self, category: str, monthly_limit: float, kind: str = "discretionary") -> Dict[str, Any]:
        cat = category.strip()
        if not cat:
            raise ValueError("Category name required")
        limit_val = max(0.0, float(monthly_limit))
        k = kind if kind in ("essential", "discretionary") else "discretionary"
        with self._connect() as conn:
            conn.execute(
                """
                INSERT INTO budgets (category, monthly_limit, kind)
                VALUES (?, ?, ?)
                ON CONFLICT(category) DO UPDATE SET monthly_limit = excluded.monthly_limit, kind = excluded.kind
                """,
                (cat, limit_val, k),
            )
            row = conn.execute("SELECT * FROM budgets WHERE category = ?", (cat,)).fetchone()
            return dict(row)

    def delete_budget(self, category: str) -> bool:
        with self._connect() as conn:
            cur = conn.execute("DELETE FROM budgets WHERE LOWER(category) = LOWER(?)", (category.strip(),))
            return cur.rowcount > 0

    # ------------------------------------------------------------------
    # Transactions
    # ------------------------------------------------------------------
    def list_transactions(self, limit: int = 500, category: Optional[str] = None) -> List[Dict[str, Any]]:
        with self._connect() as conn:
            if category and category != "All":
                rows = conn.execute(
                    "SELECT * FROM transactions WHERE category = ? ORDER BY date DESC, id DESC LIMIT ?",
                    (category, limit),
                ).fetchall()
            else:
                rows = conn.execute(
                    "SELECT * FROM transactions ORDER BY date DESC, id DESC LIMIT ?",
                    (limit,),
                ).fetchall()
            return [dict(r) for r in rows]

    def add_transaction(self, data: Dict[str, Any]) -> Dict[str, Any]:
        now = datetime.now().isoformat(timespec="seconds")
        tx_date = str(data.get("date") or date.today().isoformat())[:10]
        merchant = str(data.get("merchant") or "Purchase").strip() or "Purchase"
        category = str(data.get("category") or "").strip()
        if not category or category == "Auto":
            category = infer_category(merchant + " " + str(data.get("notes") or ""))
        amount = abs(float(data.get("amount") or 0.0))
        tx_type = str(data.get("tx_type") or "expense").lower()
        source = str(data.get("source") or "manual")
        notes = str(data.get("notes") or "")

        with self._connect() as conn:
            # Ensure category exists in budgets table
            conn.execute(
                "INSERT OR IGNORE INTO budgets (category, monthly_limit, kind) VALUES (?, 100.0, 'discretionary')",
                (category,),
            )
            cur = conn.execute(
                """
                INSERT INTO transactions (date, merchant, category, amount, tx_type, source, notes, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (tx_date, merchant, category, amount, tx_type, source, notes, now),
            )
            row = conn.execute("SELECT * FROM transactions WHERE id = ?", (cur.lastrowid,)).fetchone()
            return dict(row)

    def has_similar_transaction(
        self,
        tx_date: str,
        amount: float,
        window_days: int = 3,
        sources: Optional[Tuple[str, ...]] = None,
    ) -> Optional[Dict[str, Any]]:
        """Find an existing transaction with the same amount within ±window_days."""
        dt = date.fromisoformat(str(tx_date)[:10])
        lo = (dt - timedelta(days=window_days)).isoformat()
        hi = (dt + timedelta(days=window_days)).isoformat()
        amt = round(abs(float(amount)), 2)
        with self._connect() as conn:
            if sources:
                placeholders = ",".join("?" for _ in sources)
                row = conn.execute(
                    f"""
                    SELECT * FROM transactions
                    WHERE date >= ? AND date <= ?
                      AND ABS(amount - ?) < 0.01
                      AND LOWER(source) IN ({placeholders})
                    ORDER BY ABS(julianday(date) - julianday(?)) ASC, id DESC
                    LIMIT 1
                    """,
                    (lo, hi, amt, *[s.lower() for s in sources], dt.isoformat()),
                ).fetchone()
            else:
                row = conn.execute(
                    """
                    SELECT * FROM transactions
                    WHERE date >= ? AND date <= ?
                      AND ABS(amount - ?) < 0.01
                    ORDER BY ABS(julianday(date) - julianday(?)) ASC, id DESC
                    LIMIT 1
                    """,
                    (lo, hi, amt, dt.isoformat()),
                ).fetchone()
            return dict(row) if row else None

    def reconcile_or_add_plaid_transaction(self, data: Dict[str, Any]) -> Tuple[Dict[str, Any], bool]:
        """Reconcile a settled Plaid tx against any temporary live/email alert row, or insert fresh.

        Returns (tx_row, was_reconciled_from_alert).
        """
        tx_date = str(data.get("date") or date.today().isoformat())[:10]
        amt = round(abs(float(data.get("amount") or 0.0)), 2)
        merchant = str(data.get("merchant") or "Purchase").strip()[:80]
        category = str(data.get("category") or "Auto").strip()
        if not category or category == "Auto":
            category = infer_category(merchant)
        notes = str(data.get("notes") or "Plaid").strip()

        # 1. If a temporary alert row matches this amount within ±4 days, upgrade it in-place to Plaid!
        temp = self.has_similar_transaction(
            tx_date, amt, window_days=4, sources=("live_alert", "email_alert", "notification")
        )
        if temp:
            with self._connect() as conn:
                conn.execute(
                    """
                    UPDATE transactions
                    SET date = ?, merchant = ?, category = ?, source = 'plaid', notes = ?
                    WHERE id = ?
                    """,
                    (tx_date, merchant, category, notes, int(temp["id"])),
                )
                row = conn.execute("SELECT * FROM transactions WHERE id = ?", (int(temp["id"]),)).fetchone()
                return dict(row), True

        # 2. Otherwise insert fresh Plaid transaction
        return self.add_transaction({**data, "date": tx_date, "merchant": merchant, "category": category, "amount": amt, "source": "plaid", "notes": notes}), False

    def update_transaction(self, tx_id: int, data: Dict[str, Any]) -> Optional[Dict[str, Any]]:
        allowed = {"date", "merchant", "category", "amount", "tx_type", "notes"}
        updates = {}
        for k, v in (data or {}).items():
            if k not in allowed or v is None:
                continue
            if k == "amount":
                updates[k] = round(abs(float(v)), 2)
            elif k == "date":
                updates[k] = str(v).strip()[:10]
            else:
                updates[k] = str(v).strip()
        if not updates:
            return None
        with self._connect() as conn:
            sets = ", ".join(f"{k} = ?" for k in updates)
            conn.execute(f"UPDATE transactions SET {sets} WHERE id = ?", (*updates.values(), int(tx_id)))
            row = conn.execute("SELECT * FROM transactions WHERE id = ?", (int(tx_id),)).fetchone()
            return dict(row) if row else None

    def delete_transaction(self, tx_id: int) -> bool:
        with self._connect() as conn:
            cur = conn.execute("DELETE FROM transactions WHERE id = ?", (tx_id,))
            return cur.rowcount > 0

    # ------------------------------------------------------------------
    # Chat Threads, Chat Messages & Daily Summaries
    # ------------------------------------------------------------------
    def _ensure_default_thread(self, conn: sqlite3.Connection) -> int:
        row = conn.execute("SELECT id FROM chat_threads ORDER BY updated_at DESC, id DESC LIMIT 1").fetchone()
        if row:
            return int(row["id"])
        now = datetime.now().isoformat(timespec="seconds")
        cur = conn.execute(
            "INSERT INTO chat_threads (title, created_at, updated_at) VALUES ('Main Chat', ?, ?)",
            (now, now),
        )
        return int(cur.lastrowid)

    def get_default_thread_id(self) -> int:
        with self._connect() as conn:
            return self._ensure_default_thread(conn)

    def list_chat_threads(self, limit: int = 50) -> List[Dict[str, Any]]:
        with self._connect() as conn:
            self._ensure_default_thread(conn)
            rows = conn.execute(
                """
                SELECT
                    t.id,
                    t.title,
                    t.created_at,
                    t.updated_at,
                    (SELECT COUNT(*) FROM chat_messages m WHERE m.thread_id = t.id) AS message_count,
                    COALESCE(
                        (SELECT substr(m.content, 1, 80) FROM chat_messages m WHERE m.thread_id = t.id ORDER BY m.id DESC LIMIT 1),
                        ''
                    ) AS preview
                FROM chat_threads t
                ORDER BY t.updated_at DESC, t.id DESC
                LIMIT ?
                """,
                (limit,),
            ).fetchall()
            return [dict(r) for r in rows]

    def create_chat_thread(self, title: str = "New Chat") -> Dict[str, Any]:
        clean = (title or "New Chat").strip()[:80] or "New Chat"
        now = datetime.now().isoformat(timespec="seconds")
        with self._connect() as conn:
            cur = conn.execute(
                "INSERT INTO chat_threads (title, created_at, updated_at) VALUES (?, ?, ?)",
                (clean, now, now),
            )
            tid = int(cur.lastrowid)
            return {
                "id": tid,
                "title": clean,
                "created_at": now,
                "updated_at": now,
                "message_count": 0,
                "preview": "",
            }

    def rename_chat_thread(self, thread_id: int, title: str) -> Optional[Dict[str, Any]]:
        clean = (title or "").strip()[:80]
        if not clean:
            return None
        now = datetime.now().isoformat(timespec="seconds")
        with self._connect() as conn:
            cur = conn.execute(
                "UPDATE chat_threads SET title = ?, updated_at = ? WHERE id = ?",
                (clean, now, int(thread_id)),
            )
            if cur.rowcount == 0:
                return None
            row = conn.execute("SELECT * FROM chat_threads WHERE id = ?", (int(thread_id),)).fetchone()
            return dict(row) if row else None

    def delete_chat_thread(self, thread_id: int) -> Tuple[bool, int]:
        """Delete a chat thread and its messages; returns (deleted, next_active_thread_id)."""
        tid = int(thread_id)
        with self._connect() as conn:
            conn.execute("DELETE FROM chat_messages WHERE thread_id = ?", (tid,))
            cur = conn.execute("DELETE FROM chat_threads WHERE id = ?", (tid,))
            next_id = self._ensure_default_thread(conn)
            return cur.rowcount > 0, next_id

    def list_chat_messages(self, limit: int = 60, thread_id: Optional[int] = None) -> List[Dict[str, Any]]:
        with self._connect() as conn:
            tid = int(thread_id) if thread_id is not None else self._ensure_default_thread(conn)
            rows = conn.execute(
                "SELECT * FROM (SELECT * FROM chat_messages WHERE thread_id = ? ORDER BY id DESC LIMIT ?) ORDER BY id ASC",
                (tid, limit),
            ).fetchall()
            return [dict(r) for r in rows]

    def add_chat_message(
        self,
        role: str,
        content: str,
        model: str = "",
        artifacts_json: str = "",
        thread_id: Optional[int] = None,
    ) -> Dict[str, Any]:
        now = datetime.now().isoformat(timespec="seconds")
        with self._connect() as conn:
            tid = int(thread_id) if thread_id is not None else self._ensure_default_thread(conn)
            # Ensure target thread exists
            trow = conn.execute("SELECT id, title FROM chat_threads WHERE id = ?", (tid,)).fetchone()
            if not trow:
                tid = self._ensure_default_thread(conn)
                trow = conn.execute("SELECT id, title FROM chat_threads WHERE id = ?", (tid,)).fetchone()

            cur = conn.execute(
                "INSERT INTO chat_messages (role, content, model, created_at, artifacts_json, thread_id) VALUES (?, ?, ?, ?, ?, ?)",
                (role, content, model, now, artifacts_json or "", tid),
            )
            # Auto-title a fresh "New Chat" from the first user prompt
            if role == "user" and trow and str(trow["title"]).strip().lower() == "new chat":
                first_line = " ".join(str(content or "").splitlines()[0].split()).strip()
                if first_line.startswith("> "):
                    first_line = " ".join(str(content or "").split("\n\n", 1)[-1].split()).strip()
                auto_title = (first_line[:44].rstrip(" ,.;:-") + ("…" if len(first_line) > 44 else "")) or "New Chat"
                conn.execute(
                    "UPDATE chat_threads SET title = ?, updated_at = ? WHERE id = ?",
                    (auto_title, now, tid),
                )
            else:
                conn.execute("UPDATE chat_threads SET updated_at = ? WHERE id = ?", (now, tid))

            row = conn.execute("SELECT * FROM chat_messages WHERE id = ?", (cur.lastrowid,)).fetchone()
            return dict(row)

    def clear_chat(self, thread_id: Optional[int] = None) -> None:
        with self._connect() as conn:
            if thread_id is not None:
                tid = int(thread_id)
                conn.execute("DELETE FROM chat_messages WHERE thread_id = ?", (tid,))
                conn.execute(
                    "INSERT INTO cdc_events (table_name, op, record_id, payload_json) VALUES ('chat_messages', 'CLEAR', ?, '{}')",
                    (str(tid),),
                )
            else:
                conn.execute("DELETE FROM chat_messages")
                conn.execute(
                    "INSERT INTO cdc_events (table_name, op, record_id, payload_json) VALUES ('chat_messages', 'CLEAR', 'all', '{}')"
                )

    def list_daily_summaries(self, limit: int = 30) -> List[Dict[str, Any]]:
        with self._connect() as conn:
            rows = conn.execute(
                "SELECT * FROM daily_summaries ORDER BY id DESC LIMIT ?", (limit,)
            ).fetchall()
            return [dict(r) for r in rows]

    def has_summary_for_date(self, summary_date: str) -> bool:
        with self._connect() as conn:
            row = conn.execute(
                "SELECT 1 FROM daily_summaries WHERE summary_date = ? LIMIT 1", (summary_date,)
            ).fetchone()
            return row is not None

    def add_daily_summary(
        self, summary_date: str, content: str, model: str = "", pushed_to_phone: bool = False
    ) -> Dict[str, Any]:
        now = datetime.now().isoformat(timespec="seconds")
        with self._connect() as conn:
            cur = conn.execute(
                """
                INSERT INTO daily_summaries (summary_date, content, model, pushed_to_phone, created_at)
                VALUES (?, ?, ?, ?, ?)
                """,
                (summary_date, content, model, 1 if pushed_to_phone else 0, now),
            )
            row = conn.execute("SELECT * FROM daily_summaries WHERE id = ?", (cur.lastrowid,)).fetchone()
            return dict(row)

    def upsert_weekly_report(
        self,
        analysis: Dict[str, Any],
        summary_text: str,
        model: str = "",
    ) -> Dict[str, Any]:
        import json as _json

        now = datetime.now().isoformat(timespec="seconds")
        wk_start = str(analysis.get("week_start") or "")
        wk_end = str(analysis.get("week_end") or "")
        with self._connect() as conn:
            conn.execute(
                """
                INSERT INTO weekly_reports (
                    week_start, week_end, total_spent, baseline_weekly_avg,
                    monthly_drift_dollars, debt_free_delay_months, extra_interest_cost,
                    status, anomalies_json, categories_json, analysis_json,
                    summary_text, model, created_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(week_start, week_end) DO UPDATE SET
                    total_spent = excluded.total_spent,
                    baseline_weekly_avg = excluded.baseline_weekly_avg,
                    monthly_drift_dollars = excluded.monthly_drift_dollars,
                    debt_free_delay_months = excluded.debt_free_delay_months,
                    extra_interest_cost = excluded.extra_interest_cost,
                    status = excluded.status,
                    anomalies_json = excluded.anomalies_json,
                    categories_json = excluded.categories_json,
                    analysis_json = excluded.analysis_json,
                    summary_text = excluded.summary_text,
                    model = excluded.model,
                    created_at = excluded.created_at
                """,
                (
                    wk_start,
                    wk_end,
                    float(analysis.get("total_spent") or 0.0),
                    float(analysis.get("baseline_weekly_avg") or 0.0),
                    float(analysis.get("monthly_drift_dollars") or 0.0),
                    int(analysis.get("debt_free_delay_months") or 0),
                    float(analysis.get("extra_interest_cost") or 0.0),
                    str(analysis.get("status") or "on_track"),
                    _json.dumps(analysis.get("anomalies") or []),
                    _json.dumps(analysis.get("categories") or []),
                    _json.dumps(analysis),
                    str(summary_text or ""),
                    str(model or ""),
                    now,
                ),
            )
            row = conn.execute(
                "SELECT * FROM weekly_reports WHERE week_start = ? AND week_end = ?",
                (wk_start, wk_end),
            ).fetchone()
            return self._hydrate_weekly_report(dict(row))

    def _hydrate_weekly_report(self, row: Dict[str, Any]) -> Dict[str, Any]:
        import json as _json

        for src, dst, default in (
            ("anomalies_json", "anomalies", []),
            ("categories_json", "categories", []),
            ("analysis_json", "analysis", {}),
        ):
            try:
                row[dst] = _json.loads(row.get(src) or "") if row.get(src) else default
            except Exception:
                row[dst] = default
        return row

    def list_weekly_reports(self, limit: int = 12) -> List[Dict[str, Any]]:
        with self._connect() as conn:
            rows = conn.execute(
                "SELECT * FROM weekly_reports ORDER BY week_end DESC, id DESC LIMIT ?",
                (limit,),
            ).fetchall()
            return [self._hydrate_weekly_report(dict(r)) for r in rows]

    def has_recent_weekly_report(self, max_age_days: int = 6) -> bool:
        cutoff = (date.today() - timedelta(days=max_age_days)).isoformat()
        with self._connect() as conn:
            row = conn.execute(
                "SELECT 1 FROM weekly_reports WHERE week_end >= ? LIMIT 1",
                (cutoff,),
            ).fetchone()
            return row is not None

    # ------------------------------------------------------------------
    # Settings & Notification Logs
    # ------------------------------------------------------------------
    def get_settings(self) -> Dict[str, str]:
        with self._connect() as conn:
            rows = conn.execute("SELECT key, value FROM settings").fetchall()
            return {r["key"]: r["value"] for r in rows}

    def update_settings(self, updates: Dict[str, Any]) -> Dict[str, str]:
        allowed = {
            "gemini_api_key",
            "gemini_model",
            "gemini_thinking_level",
            "ntfy_enabled",
            "ntfy_server",
            "ntfy_topic",
            "ntfy_alert_mode",
            "daily_summary_enabled",
            "daily_summary_time",
            "webhook_token",
            "plaid_env",
            "plaid_client_id",
            "plaid_secret",
            "plaid_access_token",
            "plaid_link_token",
            "plaid_cursor",
            "plaid_institution_name",
            "plaid_poll_minutes",
            "email_enabled",
            "email_imap_host",
            "email_imap_port",
            "email_username",
            "email_password",
            "email_folder",
            "email_poll_minutes",
            "email_lookback_days",
            "email_sender_filter",
            "payoff_plan_json",
        }
        with self._connect() as conn:
            for k, v in updates.items():
                if k in allowed and v is not None:
                    # Don't overwrite secrets with masked placeholders
                    if k in ("gemini_api_key", "email_password", "plaid_secret") and str(v).startswith("••••"):
                        continue
                    conn.execute(
                        "INSERT INTO settings (key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                        (k, str(v).strip()),
                    )
        return self.get_settings()

    def is_email_processed(self, uid_key: str) -> bool:
        with self._connect() as conn:
            row = conn.execute(
                "SELECT 1 FROM processed_emails WHERE uid_key = ? LIMIT 1", (uid_key,)
            ).fetchone()
            return row is not None

    def mark_email_processed(
        self, uid_key: str, subject: str, sender: str, kind: str, parsed_summary: str
    ) -> None:
        now = datetime.now().isoformat(timespec="seconds")
        with self._connect() as conn:
            conn.execute(
                """
                INSERT OR IGNORE INTO processed_emails (uid_key, subject, sender, kind, parsed_summary, processed_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """,
                (uid_key, subject, sender, kind, parsed_summary, now),
            )

    def list_processed_emails(self, limit: int = 20) -> List[Dict[str, Any]]:
        with self._connect() as conn:
            rows = conn.execute(
                "SELECT * FROM processed_emails ORDER BY processed_at DESC LIMIT ?", (limit,)
            ).fetchall()
            return [dict(r) for r in rows]

    def emit_cdc_event(
        self,
        table_name: str,
        op: str = "UPDATE",
        record_id: str = "1",
        payload: Optional[Dict[str, Any]] = None,
    ) -> None:
        with self._connect() as conn:
            conn.execute(
                "INSERT INTO cdc_events (table_name, op, record_id, payload_json) VALUES (?, ?, ?, ?)",
                (table_name, op, str(record_id), json.dumps(payload or {})),
            )

    def list_cdc_events(self, since_seq: int = 0, limit: int = 100) -> List[Dict[str, Any]]:
        with self._connect() as conn:
            rows = conn.execute(
                "SELECT seq, table_name, op, record_id, payload_json, created_at FROM cdc_events WHERE seq > ? ORDER BY seq ASC LIMIT ?",
                (max(0, int(since_seq)), limit),
            ).fetchall()
            return [dict(r) for r in rows]

    def latest_cdc_seq(self) -> int:
        with self._connect() as conn:
            row = conn.execute("SELECT COALESCE(MAX(seq), 0) AS m FROM cdc_events").fetchone()
            return int(row["m"]) if row else 0

    def prune_old_logs(self, max_cdc: int = 2000, max_notifications: int = 500) -> None:
        """Keep cdc_events and notification_logs bounded over long-term use."""
        conn = sqlite3.connect(self.db_path, timeout=15.0)
        try:
            with conn:
                conn.execute(
                    """
                    DELETE FROM cdc_events
                    WHERE seq <= COALESCE(
                        (SELECT seq FROM cdc_events ORDER BY seq DESC LIMIT 1 OFFSET ?),
                        0
                    )
                    """,
                    (max(100, int(max_cdc)),),
                )
                conn.execute(
                    """
                    DELETE FROM notification_logs
                    WHERE id <= COALESCE(
                        (SELECT id FROM notification_logs ORDER BY id DESC LIMIT 1 OFFSET ?),
                        0
                    )
                    """,
                    (max(50, int(max_notifications)),),
                )
        finally:
            conn.close()

    def log_notification(
        self, channel: str, title: str, message: str, priority: str, status: str, error: str = ""
    ) -> Dict[str, Any]:
        now = datetime.now().isoformat(timespec="seconds")
        with self._connect() as conn:
            cur = conn.execute(
                """
                INSERT INTO notification_logs (channel, title, message, priority, status, error, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """,
                (channel, title, message, priority, status, error, now),
            )
            row = conn.execute(
                "SELECT * FROM notification_logs WHERE id = ?", (cur.lastrowid,)
            ).fetchone()
            return dict(row)

    def list_notification_logs(self, limit: int = 30) -> List[Dict[str, Any]]:
        with self._connect() as conn:
            rows = conn.execute(
                "SELECT * FROM notification_logs ORDER BY id DESC LIMIT ?", (limit,)
            ).fetchall()
            return [dict(r) for r in rows]

    def list_plaid_items(self) -> List[Dict[str, Any]]:
        with self._connect() as conn:
            rows = conn.execute(
                "SELECT id, institution_name, item_type, access_token, cursor, last_synced, created_at "
                "FROM plaid_items ORDER BY id ASC"
            ).fetchall()
            return [dict(r) for r in rows]

    def upsert_plaid_item(
        self,
        institution_name: str,
        item_type: str,
        access_token: str,
        cursor: str = "",
    ) -> Dict[str, Any]:
        now = datetime.now().isoformat(timespec="seconds")
        clean_token = (access_token or "").strip()
        clean_type = (item_type or "bank").strip().lower()
        if clean_type not in ("bank", "student_loans", "brokerage"):
            clean_type = "bank"
        clean_inst = (institution_name or "Connected Institution").strip()
        with self._connect() as conn:
            conn.execute(
                """
                INSERT INTO plaid_items (institution_name, item_type, access_token, cursor, last_synced, created_at)
                VALUES (?, ?, ?, ?, '', ?)
                ON CONFLICT(access_token) DO UPDATE SET
                    institution_name = excluded.institution_name,
                    item_type = excluded.item_type,
                    cursor = CASE WHEN excluded.cursor != '' THEN excluded.cursor ELSE plaid_items.cursor END
                """,
                (clean_inst, clean_type, clean_token, cursor or "", now),
            )
            row = conn.execute(
                "SELECT * FROM plaid_items WHERE access_token = ?", (clean_token,)
            ).fetchone()
            return dict(row)

    def update_plaid_item_sync(self, item_id: int, cursor: str) -> None:
        now = datetime.now().isoformat(timespec="seconds")
        with self._connect() as conn:
            conn.execute(
                "UPDATE plaid_items SET cursor = ?, last_synced = ? WHERE id = ?",
                (cursor or "", now, int(item_id)),
            )

    def delete_plaid_item(self, item_id: int) -> bool:
        with self._connect() as conn:
            cur = conn.execute("DELETE FROM plaid_items WHERE id = ?", (int(item_id),))
            return cur.rowcount > 0

    def list_investments(self) -> List[Dict[str, Any]]:
        with self._connect() as conn:
            rows = conn.execute(
                "SELECT id, account_name, institution_name, account_type, balance, cost_basis, holdings_count, updated_at "
                "FROM investments ORDER BY balance DESC"
            ).fetchall()
            return [dict(r) for r in rows]

    def upsert_investment(
        self,
        account_name: str,
        institution_name: str,
        account_type: str,
        balance: float,
        cost_basis: float = 0.0,
        holdings_count: int = 0,
    ) -> Dict[str, Any]:
        now = datetime.now().isoformat(timespec="seconds")
        with self._connect() as conn:
            existing = conn.execute(
                "SELECT id FROM investments WHERE LOWER(account_name) = LOWER(?) AND LOWER(institution_name) = LOWER(?)",
                (account_name.strip(), institution_name.strip()),
            ).fetchone()
            if existing:
                conn.execute(
                    """
                    UPDATE investments
                    SET account_type = ?, balance = ?, cost_basis = ?, holdings_count = ?, updated_at = ?
                    WHERE id = ?
                    """,
                    (account_type, float(balance), float(cost_basis), int(holdings_count), now, existing["id"]),
                )
                row = conn.execute("SELECT * FROM investments WHERE id = ?", (existing["id"],)).fetchone()
            else:
                cur = conn.execute(
                    """
                    INSERT INTO investments (account_name, institution_name, account_type, balance, cost_basis, holdings_count, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """,
                    (account_name.strip(), institution_name.strip(), account_type, float(balance), float(cost_basis), int(holdings_count), now),
                )
                row = conn.execute("SELECT * FROM investments WHERE id = ?", (cur.lastrowid,)).fetchone()
            return dict(row)

    def update_investment(self, inv_id: int, data: Dict[str, Any]) -> Optional[Dict[str, Any]]:
        allowed = {"account_name", "institution_name", "account_type", "balance", "cost_basis", "holdings_count"}
        updates: Dict[str, Any] = {}
        for k, v in (data or {}).items():
            if k not in allowed or v is None:
                continue
            if k in ("balance", "cost_basis"):
                updates[k] = float(v)
            elif k == "holdings_count":
                updates[k] = int(v)
            else:
                updates[k] = str(v).strip()
        if not updates:
            return None
        updates["updated_at"] = datetime.now().isoformat(timespec="seconds")
        with self._connect() as conn:
            sets = ", ".join(f"{k} = ?" for k in updates)
            conn.execute(f"UPDATE investments SET {sets} WHERE id = ?", (*updates.values(), int(inv_id)))
            row = conn.execute("SELECT * FROM investments WHERE id = ?", (int(inv_id),)).fetchone()
            return dict(row) if row else None

    def delete_investment(self, inv_id: int) -> bool:
        with self._connect() as conn:
            cur = conn.execute("DELETE FROM investments WHERE id = ?", (int(inv_id),))
            return cur.rowcount > 0

    # ------------------------------------------------------------------
    # Pending Agent Actions (Require Explicit User Confirmation)
    # ------------------------------------------------------------------
    def create_pending_action(self, action: str, summary: str, payload_json: str) -> Dict[str, Any]:
        now = datetime.now().isoformat(timespec="seconds")
        with self._connect() as conn:
            cur = conn.execute(
                """
                INSERT INTO pending_actions (action, summary, payload_json, status, result_json, created_at, resolved_at)
                VALUES (?, ?, ?, 'pending', '', ?, '')
                """,
                (action.strip().lower(), summary.strip(), payload_json, now),
            )
            row = conn.execute("SELECT * FROM pending_actions WHERE id = ?", (cur.lastrowid,)).fetchone()
            return dict(row)

    def get_pending_action(self, action_id: int) -> Optional[Dict[str, Any]]:
        with self._connect() as conn:
            row = conn.execute("SELECT * FROM pending_actions WHERE id = ?", (int(action_id),)).fetchone()
            return dict(row) if row else None

    def list_pending_actions(self, status: Optional[str] = None, limit: int = 30) -> List[Dict[str, Any]]:
        with self._connect() as conn:
            if status:
                rows = conn.execute(
                    "SELECT * FROM pending_actions WHERE status = ? ORDER BY id DESC LIMIT ?",
                    (status, limit),
                ).fetchall()
            else:
                rows = conn.execute(
                    "SELECT * FROM pending_actions ORDER BY id DESC LIMIT ?",
                    (limit,),
                ).fetchall()
            return [dict(r) for r in rows]

    def resolve_pending_action(self, action_id: int, status: str, result_json: str = "") -> Optional[Dict[str, Any]]:
        now = datetime.now().isoformat(timespec="seconds")
        with self._connect() as conn:
            conn.execute(
                "UPDATE pending_actions SET status = ?, result_json = ?, resolved_at = ? WHERE id = ?",
                (status, result_json, now, int(action_id)),
            )
            row = conn.execute("SELECT * FROM pending_actions WHERE id = ?", (int(action_id),)).fetchone()
            return dict(row) if row else None

    def export_all(self) -> Dict[str, Any]:
        return {
            "exported_at": datetime.now().isoformat(timespec="seconds"),
            "profile": self.get_profile(),
            "debts": self.list_debts(),
            "investments": self.list_investments(),
            "budgets": self.list_budgets(),
            "transactions": self.list_transactions(limit=5000),
            "daily_summaries": self.list_daily_summaries(limit=90),
        }
