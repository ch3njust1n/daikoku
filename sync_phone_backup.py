"""Safely merge an Android budgetpilot.db backup into the Mac server finance.db.

Copies Plaid credentials/cursor, Gemini settings (if set), profile, budgets,
debts, and transactions without printing any secrets to stdout.
"""

from datetime import datetime
import os
import sqlite3
import sys

from db import DEFAULT_DB_PATH, FinanceDB


PLAID_KEYS = [
    "plaid_env",
    "plaid_client_id",
    "plaid_secret",
    "plaid_access_token",
    "plaid_institution_name",
    "plaid_cursor",
]

GEMINI_KEYS = [
    "gemini_api_key",
    "gemini_model",
    "gemini_thinking_level",
]


def merge_phone_backup(backup_db_path: str, server_db_path: str = DEFAULT_DB_PATH) -> dict:
    if not os.path.exists(backup_db_path) or os.path.getsize(backup_db_path) == 0:
        raise ValueError(f"Backup DB missing or empty: {backup_db_path}")

    # Ensure server schema & triggers exist
    FinanceDB(server_db_path)

    src = sqlite3.connect(backup_db_path)
    src.row_factory = sqlite3.Row
    dst = sqlite3.connect(server_db_path, timeout=15.0)
    dst.row_factory = sqlite3.Row

    now = datetime.now().strftime("%Y-%m-%d %H:%M:%S")
    stats = {
        "settings_copied": 0,
        "plaid_linked": False,
        "institution": "",
        "debts_added": 0,
        "debts_updated": 0,
        "tx_added": 0,
        "tx_skipped": 0,
        "budgets_synced": 0,
    }

    try:
        with dst:
            # 1. Settings (Plaid + Gemini)
            src_settings = {
                row["key"]: row["value"]
                for row in src.execute("SELECT key, value FROM settings").fetchall()
            }
            for key in PLAID_KEYS + GEMINI_KEYS:
                val = (src_settings.get(key) or "").strip()
                if val:
                    dst.execute(
                        "INSERT INTO settings (key, value) VALUES (?, ?) "
                        "ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                        (key, val),
                    )
                    stats["settings_copied"] += 1
            if src_settings.get("plaid_access_token", "").strip():
                stats["plaid_linked"] = True
                stats["institution"] = src_settings.get("plaid_institution_name", "").strip()

            # 2. Profile
            prof = src.execute("SELECT * FROM profile WHERE id = 1").fetchone()
            if prof:
                dst.execute(
                    """
                    UPDATE profile SET
                        pay_type = ?, gross_annual = ?, hourly_rate = ?, hours_per_week = ?,
                        pay_frequency = ?, filing_status = ?, state = ?, local_tax_pct = ?,
                        retirement_401k_pct = ?, health_insurance_per_paycheck = ?,
                        hsa_per_paycheck = ?, posttax_per_paycheck = ?,
                        target_city = ?, candidate_rent = ?, utilities_monthly = ?,
                        non_rent_essentials = ?, extra_debt_payment = ?, debt_strategy = ?,
                        is_demo_data = 0, updated_at = ?
                    WHERE id = 1
                    """,
                    (
                        prof["pay_type"],
                        prof["gross_annual"],
                        prof["hourly_rate"],
                        prof["hours_per_week"],
                        prof["pay_frequency"],
                        prof["filing_status"],
                        prof["state"],
                        prof["local_tax_pct"],
                        prof["retirement_401k_pct"],
                        prof["health_per_paycheck"],
                        prof["hsa_per_paycheck"],
                        prof["posttax_per_paycheck"],
                        prof["target_city"],
                        prof["candidate_rent"],
                        prof["utilities_monthly"],
                        prof["non_rent_essentials"],
                        prof["extra_debt_payment"],
                        prof["debt_strategy"],
                        now,
                    ),
                )

            # 3. Budgets
            for b in src.execute("SELECT category, monthly_limit, kind FROM budgets").fetchall():
                dst.execute(
                    "INSERT INTO budgets (category, monthly_limit, kind) VALUES (?, ?, ?) "
                    "ON CONFLICT(category) DO UPDATE SET monthly_limit = excluded.monthly_limit, kind = excluded.kind",
                    (b["category"], b["monthly_limit"], b["kind"]),
                )
                stats["budgets_synced"] += 1

            # 4. Debts (clear any demo debts first, then upsert by name)
            dst.execute("DELETE FROM debts WHERE name LIKE '%(Sample)%'")
            for d in src.execute(
                "SELECT name, category, balance, apr, min_payment, due_day FROM debts"
            ).fetchall():
                existing = dst.execute(
                    "SELECT id FROM debts WHERE LOWER(name) = LOWER(?)", (d["name"],)
                ).fetchone()
                if existing:
                    dst.execute(
                        "UPDATE debts SET category = ?, balance = ?, apr = ?, min_payment = ?, due_day = ? WHERE id = ?",
                        (d["category"], d["balance"], d["apr"], d["min_payment"], d["due_day"], existing["id"]),
                    )
                    stats["debts_updated"] += 1
                else:
                    dst.execute(
                        "INSERT INTO debts (name, category, balance, apr, min_payment, due_day, created_at) "
                        "VALUES (?, ?, ?, ?, ?, ?, ?)",
                        (d["name"], d["category"], d["balance"], d["apr"], d["min_payment"], d["due_day"], now),
                    )
                    stats["debts_added"] += 1

            # 5. Transactions (remove demo rows on server, deduplicate by date+merchant+amount+notes)
            dst.execute("DELETE FROM transactions WHERE source = 'demo'")
            for tx in src.execute(
                "SELECT date, merchant, category, amount, tx_type, source, notes FROM transactions ORDER BY date ASC, id ASC"
            ).fetchall():
                dup = dst.execute(
                    "SELECT id FROM transactions WHERE date = ? AND merchant = ? AND ABS(amount - ?) < 0.005 AND notes = ?",
                    (tx["date"], tx["merchant"], tx["amount"], tx["notes"] or ""),
                ).fetchone()
                if dup:
                    stats["tx_skipped"] += 1
                    continue
                dst.execute(
                    "INSERT INTO transactions (date, merchant, category, amount, tx_type, source, notes, created_at) "
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    (
                        tx["date"],
                        tx["merchant"],
                        tx["category"],
                        tx["amount"],
                        tx["tx_type"],
                        tx["source"],
                        tx["notes"] or "",
                        now,
                    ),
                )
                stats["tx_added"] += 1
    finally:
        src.close()
        dst.close()

    return stats


if __name__ == "__main__":
    if len(sys.argv) < 2:
        print("Usage: python3 sync_phone_backup.py <path_to_phone_backup.db>")
        sys.exit(1)
    result = merge_phone_backup(sys.argv[1])
    print("Phone backup merged into Mac finance.db:")
    for k, v in result.items():
        print(f"  {k}: {v}")
