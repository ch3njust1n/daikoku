"""Autonomous Tool-Calling Financial Data-Science Agent (Gemini 4 Function Calling).

Gives the BudgetPilot AI Coach full ability to:
1. Query any table in finance.db via SQL (transactions, debts, investments, budgets, profile, plaid_items)
2. Execute arbitrary Python 3 programs (statistical models, regressions, Monte Carlo, optimizations)
3. Run the multi-year stochastic wealth forecaster
4. Render arbitrary interactive HTML/SVG/Canvas/JS visualizations inline inside the chat
5. Modify app state (budgets, profile, debts, transactions, Plaid sync) when asked
"""

import json
import os
import re
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import threading
import time
from typing import Any, Callable, Dict, List, Optional, Tuple
import urllib.error
import urllib.request

from db import FinanceDB
from forecast_engine import run_financial_forecast
from gemini_client import (
    GEMINI_ENDPOINT_TMPL,
    VALID_THINKING_LEVELS,
    build_financial_context_text,
    chat_with_coach,
)
from plaid_sync import sync_plaid_to_server_db


_SECRET_TABLES = frozenset({"settings", "plaid_items"})
_SAFE_ANALYTICS_TABLES = (
    "profile",
    "debts",
    "investments",
    "budgets",
    "transactions",
    "daily_summaries",
    "weekly_reports",
    "chat_messages",
    "pending_actions",
)

# Model circuit-breaker: avoids wasting 22s on every turn when a primary model is degraded/503
_MODEL_COOLDOWN_LOCK = threading.Lock()
_MODEL_COOLDOWN_UNTIL: Dict[str, float] = {}
_MODEL_COOLDOWN_SECONDS = 900.0  # 15 minutes


def _order_candidates_with_cooldown(candidates: List[str]) -> List[str]:
    now = time.time()
    healthy: List[str] = []
    cooling: List[str] = []
    with _MODEL_COOLDOWN_LOCK:
        for m in candidates:
            until = _MODEL_COOLDOWN_UNTIL.get(m, 0.0)
            if until > now:
                cooling.append(m)
            else:
                if m in _MODEL_COOLDOWN_UNTIL:
                    _MODEL_COOLDOWN_UNTIL.pop(m, None)
                healthy.append(m)
    return healthy + cooling


def _mark_model_cooldown(model_name: str, seconds: float = _MODEL_COOLDOWN_SECONDS) -> None:
    with _MODEL_COOLDOWN_LOCK:
        _MODEL_COOLDOWN_UNTIL[model_name] = time.time() + seconds


def _clear_model_cooldown(model_name: str) -> None:
    with _MODEL_COOLDOWN_LOCK:
        _MODEL_COOLDOWN_UNTIL.pop(model_name, None)


TOOL_DECLARATIONS = [
    {
        "name": "query_database",
        "description": (
            "Run a read-only SQLite SELECT query against the user's live finance.db database. "
            "Tables: profile, debts(id,name,category,balance,apr,min_payment,due_day), "
            "investments(id,account_name,institution_name,account_type,balance,cost_basis,holdings_count), "
            "budgets(category,monthly_limit,kind), "
            "transactions(id,date,merchant,category,amount,tx_type,source,notes), "
            "daily_summaries, pending_actions."
        ),
        "parameters": {
            "type": "OBJECT",
            "properties": {
                "sql": {
                    "type": "STRING",
                    "description": "Read-only SQL SELECT or WITH query to run against finance.db.",
                }
            },
            "required": ["sql"],
        },
    },
    {
        "name": "run_python",
        "description": (
            "Execute a Python 3 program for data analysis, statistics, simulations, optimization, or generating custom charts. "
            "Inside the script, these helpers are pre-defined: "
            "DB_PATH (path to finance.db), query(sql) -> list[dict], and emit_html(title, html, height=380) to render an interactive HTML/SVG/JS visualization directly in the chat. "
            "Standard library modules (sqlite3, math, statistics, json, random, datetime, collections, itertools) are available. Print results to stdout."
        ),
        "parameters": {
            "type": "OBJECT",
            "properties": {
                "code": {
                    "type": "STRING",
                    "description": "Python 3 source code to execute.",
                },
                "purpose": {
                    "type": "STRING",
                    "description": "Short 4-8 word label describing what this script computes.",
                },
            },
            "required": ["code"],
        },
    },
    {
        "name": "render_visualization",
        "description": (
            "Render ANY arbitrary interactive HTML/CSS/SVG/Canvas/JS visualization directly inside the chat UI. "
            "Use sleek dark-mode aesthetics (#111317 background, #16181e cards, #f8fafc text, #94a3b8 labels, #6b8aff blue, #34d399 emerald, #fb7185 coral, Inter/system sans-serif). "
            "Must be self-contained (inline SVG, HTML Canvas, or vanilla JS — no external CDN scripts required so it renders offline instantaneously). "
            "Ideal for Sankey cash-flow diagrams, custom scatter plots, histograms, interactive sliders/calculators, heatmaps, multi-series charts, or tables."
        ),
        "parameters": {
            "type": "OBJECT",
            "properties": {
                "title": {"type": "STRING", "description": "Title shown on the visualization card."},
                "html": {"type": "STRING", "description": "Self-contained HTML fragment or full document with inline <style> and <script>."},
                "height": {"type": "INTEGER", "description": "Iframe height in pixels (240 to 620). Defaults to 360."},
            },
            "required": ["title", "html"],
        },
    },
    {
        "name": "run_financial_forecast",
        "description": "Run the 400-trial stochastic Monte Carlo multi-year net worth, debt payoff, and investment forecaster with custom parameters.",
        "parameters": {
            "type": "OBJECT",
            "properties": {
                "years": {"type": "INTEGER", "description": "Forecast horizon in years (1 to 15)."},
                "extra_monthly": {"type": "NUMBER", "description": "Extra monthly payment toward debt/investing ($)."},
                "spend_cut_monthly": {"type": "NUMBER", "description": "Additional monthly spending cut ($)."},
                "expected_return_pct": {"type": "NUMBER", "description": "Expected annual investment return % (default 8.0)."},
                "inflation_pct": {"type": "NUMBER", "description": "Annual CPI inflation % (default 3.0)."},
                "real_dollars": {"type": "BOOLEAN", "description": "True for today's inflation-adjusted dollars, False for nominal."},
            },
        },
    },
    {
        "name": "modify_app_data",
        "description": (
            "Stage a data change (add, update, or remove) in Daikoku for EXPLICIT USER CONFIRMATION. "
            "IMPORTANT: This tool does NOT execute immediately — it creates a pending confirmation card so the user can review and approve or cancel before any write occurs. "
            "Supported actions: "
            "'add_transaction' ({date, merchant, category, amount, tx_type, notes}), "
            "'update_transaction' ({id, date, merchant, category, amount, tx_type, notes}), "
            "'delete_transaction' ({id}), "
            "'set_budget' ({category, monthly_limit, kind}), "
            "'delete_budget' ({category}), "
            "'add_debt' ({name, category, balance, apr, min_payment, due_day}), "
            "'update_debt' ({id, name, category, balance, apr, min_payment, due_day}), "
            "'delete_debt' ({id}), "
            "'add_investment' ({account_name, institution_name, account_type, balance, cost_basis}), "
            "'update_investment' ({id, account_name, institution_name, account_type, balance, cost_basis}), "
            "'delete_investment' ({id}), "
            "'update_profile' ({gross_annual, state, filing_status, candidate_rent, utilities_monthly, extra_debt_payment, debt_strategy} — NOTE: updating candidate_rent or utilities_monthly automatically keeps the Housing & Rent / Utilities budgets and saved Forecast plan in sync, so NEVER also call set_budget for rent or utilities!), "
            "'update_forecast_plan' ({est_rent, est_utilities, est_food, est_other_living, est_savings, est_invest, extra_monthly, strategy, add_custom_item: {name, amount}, remove_custom_item: name} — use this for adding/removing recurring monthly expenses like CubeSmart storage or updating forecast savings/investing/living estimates!), "
            "'sync_plaid' ({})."
        ),
        "parameters": {
            "type": "OBJECT",
            "properties": {
                "action": {"type": "STRING", "description": "Action name from the supported list."},
                "summary": {
                    "type": "STRING",
                    "description": "Clear, concise human-readable summary shown on the confirmation card (e.g. 'Add $45.00 Chipotle transaction (Dining Out, 2026-12-06)' or 'Delete transaction #12 (Cloudflare $11.00)').",
                },
                "payload_json": {"type": "STRING", "description": "JSON-encoded object of parameters for the action."},
            },
            "required": ["action", "summary", "payload_json"],
        },
    },
    {
        "name": "resolve_pending_action",
        "description": (
            "Confirm or cancel a PREVIOUSLY staged pending_action ONLY AFTER the user has explicitly replied confirming or cancelling it. "
            "Never call this in the same turn you staged the action."
        ),
        "parameters": {
            "type": "OBJECT",
            "properties": {
                "action_id": {"type": "INTEGER", "description": "ID of the pending action."},
                "decision": {"type": "STRING", "description": "'confirm' or 'cancel'."},
            },
            "required": ["action_id", "decision"],
        },
    },
]


def _sqlite_ro_authorizer(action: int, arg1: Optional[str], arg2: Optional[str], dbname: Optional[str], source: Optional[str]) -> int:
    """C-level SQLite authorizer blocking writes and secret tables (settings, plaid_items)."""
    if action in (sqlite3.SQLITE_READ, sqlite3.SQLITE_SELECT, sqlite3.SQLITE_FUNCTION):
        if arg1 and str(arg1).strip().lower() in _SECRET_TABLES:
            return sqlite3.SQLITE_DENY
        return sqlite3.SQLITE_OK
    if action == sqlite3.SQLITE_PRAGMA:
        if arg2 and str(arg2).strip().lower() in _SECRET_TABLES:
            return sqlite3.SQLITE_DENY
        if arg1 and str(arg1).strip().lower() in ("table_info", "table_list", "index_list"):
            return sqlite3.SQLITE_OK
        return sqlite3.SQLITE_DENY
    return sqlite3.SQLITE_DENY


def _exec_query_database(db_path: str, sql: str) -> Dict[str, Any]:
    clean = (sql or "").strip()
    if not clean:
        return {"error": "Empty SQL query."}
    first_word = re.sub(r"^/\*.*?\*/\s*", "", clean, flags=re.S).split(None, 1)[0].upper()
    if first_word not in ("SELECT", "WITH", "PRAGMA", "EXPLAIN"):
        return {"error": "Only read-only SELECT/WITH/PRAGMA queries are allowed in query_database."}
    if re.search(r"\b(INSERT|UPDATE|DELETE|DROP|ALTER|ATTACH|DETACH|VACUUM)\b", clean, re.I):
        return {"error": "Mutating SQL keywords are blocked in query_database. Use modify_app_data instead."}
    if re.search(r"\b(settings|plaid_items)\b", clean, re.I):
        return {"error": "Access to secret tables (settings, plaid_items) is blocked."}
    try:
        conn = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True, timeout=5.0)
        conn.row_factory = sqlite3.Row
        conn.set_authorizer(_sqlite_ro_authorizer)
        try:
            cur = conn.execute(clean)
            rows = cur.fetchmany(200)
            cols = [d[0] for d in (cur.description or [])]
            return {
                "columns": cols,
                "row_count": len(rows),
                "rows": [dict(r) for r in rows],
                "truncated": len(rows) == 200,
            }
        finally:
            conn.close()
    except Exception as exc:
        return {"error": str(exc)}


def _create_sanitized_readonly_db(src_db_path: str, dst_db_path: str) -> None:
    """Create a temporary SQLite copy containing ONLY non-secret analytics tables."""
    src = sqlite3.connect(f"file:{src_db_path}?mode=ro", uri=True, timeout=5.0)
    dst = sqlite3.connect(dst_db_path, timeout=5.0)
    try:
        for tbl in _SAFE_ANALYTICS_TABLES:
            row = src.execute(
                "SELECT sql FROM sqlite_master WHERE type='table' AND name=?", (tbl,)
            ).fetchone()
            if not row or not row[0]:
                continue
            dst.execute(row[0])
            cur = src.execute(f'SELECT * FROM "{tbl}"')
            cols = [d[0] for d in (cur.description or [])]
            if not cols:
                continue
            data = cur.fetchall()
            if data:
                placeholders = ",".join("?" for _ in cols)
                col_list = ",".join(f'"{c}"' for c in cols)
                dst.executemany(f'INSERT INTO "{tbl}" ({col_list}) VALUES ({placeholders})', data)
        dst.commit()
    finally:
        src.close()
        dst.close()
    try:
        os.chmod(dst_db_path, 0o400)
    except OSError:
        pass


def _build_macos_sandbox_profile(real_tmpdir: str, real_db_path: str) -> str:
    """macOS Seatbelt profile: no network, writes restricted to tmpdir, blocks credential dirs & live DB."""
    def _sb_escape(p: str) -> str:
        return p.replace("\\", "\\\\").replace('"', '\\"')

    home = os.path.realpath(os.path.expanduser("~"))
    db_dir = os.path.dirname(real_db_path)
    blocked_read_subpaths = [
        os.path.join(home, ".ssh"),
        os.path.join(home, ".aws"),
        os.path.join(home, ".gnupg"),
        os.path.join(home, ".gemini"),
        os.path.join(home, ".config"),
        db_dir,
    ]
    deny_reads = "\n".join(
        f'(deny file-read* (subpath "{_sb_escape(p)}"))'
        for p in dict.fromkeys(blocked_read_subpaths)
        if p and not real_tmpdir.startswith(p)
    )
    return (
        "(version 1)\n"
        "(allow default)\n"
        "(deny network*)\n"
        '(deny file-write* (subpath "/"))\n'
        f'(allow file-write* (subpath "{_sb_escape(real_tmpdir)}"))\n'
        f"{deny_reads}\n"
        f'(allow file-read* (subpath "{_sb_escape(real_tmpdir)}"))\n'
    )


def _wrap_viz_html(html: str) -> str:
    """Ensure partial HTML/SVG fragments render cleanly in dark mode inside sandboxed iframes/WebViews."""
    clean = (html or "").strip()
    if not clean:
        return ""
    low = clean.lower()
    if "<html" in low or "<!doctype" in low:
        return clean
    return (
        "<!DOCTYPE html><html><head><meta charset='utf-8'>"
        "<meta name='viewport' content='width=device-width,initial-scale=1'>"
        "<style>"
        "*{box-sizing:border-box;}"
        "html,body{margin:0;padding:0;background:#111317;color:#f8fafc;"
        "font-family:-apple-system,BlinkMacSystemFont,'Inter',system-ui,sans-serif;overflow-x:hidden;}"
        "svg{max-width:100%;height:auto;display:block;}"
        "</style></head><body>"
        f"{clean}"
        "</body></html>"
    )


def _extract_inline_html_visualizations(
    text: str,
    visualizations: List[Dict[str, Any]],
) -> str:
    """Safety net: if the model wrote raw HTML/SVG charts inside prose text, extract them into visualizations."""
    if not text:
        return text
    out = text

    def _guess_title(snippet: str) -> str:
        m_h = re.search(r"<h[1-4][^>]*>(.*?)</h[1-4]>", snippet, re.I | re.S)
        if m_h:
            t = re.sub(r"<[^>]+>", "", m_h.group(1)).strip()
            if t:
                return t[:70]
        return "Interactive Chart"

    def _add_viz(snippet: str) -> None:
        s = snippet.strip()
        if not s:
            return
        low = s.lower()
        # Only promote rich visual HTML/SVG blocks (not tiny inline tags)
        if not any(tag in low for tag in ("<svg", "<canvas", "<table", "<style", "<script", "style=")):
            return
        est_h = 380
        m_ht = re.search(r"height\s*[:=]\s*[\"']?(\d{3})", s, re.I)
        if m_ht:
            est_h = max(260, min(620, int(m_ht.group(1)) + 140))
        visualizations.append(
            {
                "title": _guess_title(s),
                "html": _wrap_viz_html(s),
                "height": est_h,
            }
        )

    # 1. Extract fenced ```html ... ``` or ```svg ... ``` blocks
    def _fence_repl(m: re.Match) -> str:
        code = m.group(1)
        if any(k in code.lower() for k in ("<svg", "<div", "<canvas", "<table", "<!doctype", "<html")):
            _add_viz(code)
            return ""
        return m.group(0)

    out = re.sub(r"```(?:html|svg)\s*\n([\s\S]*?)```", _fence_repl, out, flags=re.I)

    # 2. Extract raw <!DOCTYPE html>...</html> or <html>...</html>
    def _doc_repl(m: re.Match) -> str:
        _add_viz(m.group(0))
        return ""

    out = re.sub(r"(?:<!DOCTYPE\s+html[^>]*>\s*)?<html\b[\s\S]*?</html>", _doc_repl, out, flags=re.I)

    # 3. Extract raw top-level <div ...>...</div> blocks containing charts/styling (balanced tag scan)
    while True:
        m_div = re.search(r"<div\b[^>]*style\s*=", out, re.I)
        if not m_div:
            break
        start = m_div.start()
        depth = 0
        end = -1
        for tok in re.finditer(r"<(/?)div\b[^>]*>", out[start:], re.I):
            if tok.group(1) == "/":
                depth -= 1
                if depth <= 0:
                    end = start + tok.end()
                    break
            else:
                depth += 1
        if end == -1:
            # Unclosed trailing <div> block (e.g. truncated output) — capture to end if it contains <svg or <canvas
            tail = out[start:]
            if "<svg" in tail.lower() or "<canvas" in tail.lower():
                _add_viz(tail + "</div>")
                out = out[:start]
            break
        block = out[start:end]
        if any(k in block.lower() for k in ("<svg", "<canvas", "<table", "<h3", "<h2", "display:flex", "grid")):
            _add_viz(block)
            out = out[:start] + out[end:]
        else:
            break

    # 4. Extract standalone raw <svg ...>...</svg>
    def _svg_repl(m: re.Match) -> str:
        _add_viz(m.group(0))
        return ""

    out = re.sub(r"<svg\b[\s\S]*?</svg>", _svg_repl, out, flags=re.I)
    return re.sub(r"\n{3,}", "\n\n", out).strip()


def _exec_run_python(
    db_path: str,
    code: str,
    visualizations: List[Dict[str, Any]],
    attachments: Optional[List[Dict[str, Any]]] = None,
) -> Dict[str, Any]:
    t0 = time.time()
    tmpdir = tempfile.mkdtemp(prefix="daikoku_py_")
    real_tmpdir = os.path.realpath(tmpdir)
    viz_path = os.path.join(real_tmpdir, "viz.json")
    sanitized_db = os.path.join(real_tmpdir, "analytics_ro.db")
    script_path = os.path.join(real_tmpdir, "run.py")
    att_map: Dict[str, str] = {}

    try:
        _create_sanitized_readonly_db(db_path, sanitized_db)

        # Copy any user-attached files read-only into sandbox tmpdir so Python can inspect CSV/TXT/JSON/PDFs
        if attachments:
            att_dir = os.path.join(real_tmpdir, "attachments")
            os.makedirs(att_dir, exist_ok=True)
            for idx, att in enumerate(attachments):
                src_p = att.get("saved_path")
                orig_name = str(att.get("name") or f"file_{idx}")
                safe_name = re.sub(r"[^A-Za-z0-9._-]", "_", os.path.basename(orig_name))[:80] or f"file_{idx}"
                dst_p = os.path.join(att_dir, f"{idx}_{safe_name}")
                if src_p and os.path.isfile(src_p):
                    shutil.copyfile(src_p, dst_p)
                    os.chmod(dst_p, 0o400)
                    att_map[orig_name] = dst_p

        prelude = f"""
import sqlite3, json, math, statistics, random, datetime, collections, itertools, csv
DB_PATH = {json.dumps(sanitized_db)}
ATTACHMENTS = {json.dumps(att_map)}
_VIZ_OUT = []

def query(sql, params=()):
    conn = sqlite3.connect(f"file:{{DB_PATH}}?mode=ro", uri=True, timeout=5.0)
    conn.row_factory = sqlite3.Row
    try:
        return [dict(r) for r in conn.execute(sql, params).fetchall()]
    finally:
        conn.close()

def emit_html(title, html, height=380):
    _VIZ_OUT.append({{"title": str(title), "html": str(html), "height": int(height)}})
"""
        epilogue = f"""
with open({json.dumps(viz_path)}, "w", encoding="utf-8") as _fh:
    json.dump(_VIZ_OUT, _fh)
"""
        with open(script_path, "w", encoding="utf-8") as fh:
            fh.write(prelude + "\n" + (code or "") + "\n" + epilogue)

        # Strip all host secrets from subprocess environment
        clean_env = {
            "PATH": "/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin",
            "PYTHONIOENCODING": "utf-8",
            "PYTHONDONTWRITEBYTECODE": "1",
            "HOME": real_tmpdir,
            "TMPDIR": real_tmpdir,
        }

        cmd = [sys.executable, "-I", script_path]
        if sys.platform == "darwin" and os.path.exists("/usr/bin/sandbox-exec"):
            sb_profile = _build_macos_sandbox_profile(real_tmpdir, os.path.realpath(db_path))
            cmd = ["/usr/bin/sandbox-exec", "-p", sb_profile] + cmd

        proc = subprocess.run(
            cmd,
            capture_output=True,
            text=True,
            timeout=15,
            cwd=real_tmpdir,
            env=clean_env,
        )
        emitted = []
        if os.path.exists(viz_path) and os.path.getsize(viz_path) > 0:
            try:
                with open(viz_path, "r", encoding="utf-8") as fh:
                    emitted = json.load(fh)
            except Exception:
                emitted = []
        for v in emitted:
            if isinstance(v, dict) and v.get("html"):
                visualizations.append(
                    {
                        "title": str(v.get("title") or "Custom Visualization"),
                        "html": _wrap_viz_html(str(v["html"])),
                        "height": max(220, min(680, int(v.get("height") or 380))),
                    }
                )
        return {
            "exit_code": proc.returncode,
            "duration_sec": round(time.time() - t0, 3),
            "stdout": (proc.stdout or "")[:6000],
            "stderr": (proc.stderr or "")[:2000],
            "visualizations_emitted": len(emitted),
        }
    except subprocess.TimeoutExpired:
        return {"error": "Python execution timed out after 15 seconds."}
    except Exception as exc:
        return {"error": str(exc)}
    finally:
        shutil.rmtree(tmpdir, ignore_errors=True)


VALID_MODIFY_ACTIONS = {
    "add_transaction",
    "update_transaction",
    "delete_transaction",
    "set_budget",
    "delete_budget",
    "add_debt",
    "update_debt",
    "delete_debt",
    "add_investment",
    "update_investment",
    "delete_investment",
    "update_profile",
    "update_forecast_plan",
    "sync_plaid",
}


def _exec_modify_app_data(db: FinanceDB, action: str, payload_json: str) -> Dict[str, Any]:
    try:
        payload = json.loads(payload_json or "{}")
    except Exception as exc:
        return {"error": f"Invalid payload_json: {exc}"}

    act = (action or "").strip().lower()
    try:
        if act == "add_transaction":
            res = db.add_transaction({**payload, "source": payload.get("source") or "agent"})
            return {"ok": True, "transaction": res}
        if act == "update_transaction":
            res = db.update_transaction(int(payload["id"]), payload)
            return {"ok": bool(res), "transaction": res}
        if act == "delete_transaction":
            ok = db.delete_transaction(int(payload["id"]))
            return {"ok": ok, "deleted_id": int(payload["id"])}
        if act == "set_budget":
            res = db.upsert_budget(
                str(payload.get("category") or ""),
                float(payload.get("monthly_limit") or 0.0),
                str(payload.get("kind") or "discretionary"),
            )
            return {"ok": True, "budget": res}
        if act == "delete_budget":
            ok = db.delete_budget(str(payload.get("category") or ""))
            return {"ok": ok, "deleted_category": str(payload.get("category") or "")}
        if act == "update_profile":
            res = db.update_profile(payload)
            synced_extras = []
            # Keep Spend budgets and saved Forecast payoff_plan automatically in sync with profile rent/utilities/strategy
            if payload.get("candidate_rent") is not None:
                rent_v = max(0.0, float(payload["candidate_rent"]))
                db.upsert_budget("Housing & Rent", rent_v, "essential")
                synced_extras.append(f"Housing & Rent budget -> ${rent_v:,.0f}/mo")
            if payload.get("utilities_monthly") is not None:
                util_v = max(0.0, float(payload["utilities_monthly"]))
                db.upsert_budget("Utilities", util_v, "essential")
                synced_extras.append(f"Utilities budget -> ${util_v:,.0f}/mo")
            try:
                raw_plan = (db.get_settings().get("payoff_plan_json") or "").strip()
                if raw_plan:
                    plan = json.loads(raw_plan)
                    changed_plan = False
                    if payload.get("candidate_rent") is not None:
                        plan["est_rent"] = max(0.0, float(payload["candidate_rent"]))
                        changed_plan = True
                    if payload.get("utilities_monthly") is not None:
                        plan["est_utilities"] = max(0.0, float(payload["utilities_monthly"]))
                        changed_plan = True
                    if payload.get("debt_strategy"):
                        plan["strategy"] = str(payload["debt_strategy"]).strip().lower()
                        changed_plan = True
                    if changed_plan:
                        db.update_settings({"payoff_plan_json": json.dumps(plan)})
                        db.emit_cdc_event("payoff_plan", "UPDATE", "1", {"source": "agent_profile"})
                        synced_extras.append("Forecast payoff plan")
            except Exception:
                pass
            return {"ok": True, "profile_updated": True, "profile": res, "also_synced": synced_extras}
        if act == "update_forecast_plan":
            raw_plan = (db.get_settings().get("payoff_plan_json") or "").strip()
            prof = db.get_profile()
            plan: Dict[str, Any] = {}
            if raw_plan:
                try:
                    plan = json.loads(raw_plan)
                except Exception:
                    plan = {}
            # Seed defaults from current profile if no saved plan existed yet
            plan.setdefault("strategy", prof.get("debt_strategy") or "avalanche")
            plan.setdefault("use_budget_model", True)
            plan.setdefault("est_rent", float(prof.get("candidate_rent") or 1800.0))
            plan.setdefault("est_utilities", float(prof.get("utilities_monthly") or 175.0))
            plan.setdefault("est_food", 650.0)
            plan.setdefault("est_other_living", 600.0)
            plan.setdefault("est_savings", 400.0)
            plan.setdefault("est_invest", 300.0)
            plan.setdefault("custom_items", [])
            plan.setdefault("lump_sum", 0.0)
            plan.setdefault("years", 5)

            for num_k in ("est_rent", "est_utilities", "est_food", "est_other_living", "est_savings", "est_invest", "extra_monthly", "lump_sum"):
                if payload.get(num_k) is not None:
                    plan[num_k] = max(0.0, float(payload[num_k]))
            if payload.get("strategy"):
                plan["strategy"] = str(payload["strategy"]).strip().lower()

            items = [it for it in (plan.get("custom_items") or []) if isinstance(it, dict) and str(it.get("name") or "").strip()]
            add_item = payload.get("add_custom_item")
            if isinstance(add_item, dict) and str(add_item.get("name") or "").strip():
                new_name = str(add_item["name"]).strip()[:40]
                new_amt = round(max(0.0, float(add_item.get("amount") or 0.0)), 2)
                items = [it for it in items if str(it.get("name") or "").strip().lower() != new_name.lower()]
                items.append({"name": new_name, "amount": new_amt})
            rem_name = str(payload.get("remove_custom_item") or "").strip().lower()
            if rem_name:
                items = [it for it in items if rem_name not in str(it.get("name") or "").strip().lower()]
            plan["custom_items"] = items

            prof_sync: Dict[str, Any] = {}
            if payload.get("est_rent") is not None:
                prof_sync["candidate_rent"] = plan["est_rent"]
                db.upsert_budget("Housing & Rent", plan["est_rent"], "essential")
            if payload.get("est_utilities") is not None:
                prof_sync["utilities_monthly"] = plan["est_utilities"]
                db.upsert_budget("Utilities", plan["est_utilities"], "essential")
            if payload.get("extra_monthly") is not None:
                prof_sync["extra_debt_payment"] = plan["extra_monthly"]
            if payload.get("strategy"):
                prof_sync["debt_strategy"] = plan["strategy"]
            if prof_sync:
                db.update_profile(prof_sync)

            db.update_settings({"payoff_plan_json": json.dumps(plan)})
            db.emit_cdc_event("payoff_plan", "UPDATE", "1", {"source": "agent_plan"})
            return {"ok": True, "payoff_plan": plan}
        if act == "add_debt":
            res = db.add_debt(payload)
            return {"ok": True, "debt": res}
        if act == "update_debt":
            res = db.update_debt(int(payload["id"]), payload)
            return {"ok": bool(res), "debt": res}
        if act == "delete_debt":
            ok = db.delete_debt(int(payload["id"]))
            return {"ok": ok, "deleted_id": int(payload["id"])}
        if act == "add_investment":
            res = db.upsert_investment(
                account_name=str(payload.get("account_name") or "Investment Account"),
                institution_name=str(payload.get("institution_name") or "Manual"),
                account_type=str(payload.get("account_type") or "brokerage"),
                balance=float(payload.get("balance") or 0.0),
                cost_basis=float(payload.get("cost_basis") or 0.0),
                holdings_count=int(payload.get("holdings_count") or 0),
            )
            return {"ok": True, "investment": res}
        if act == "update_investment":
            res = db.update_investment(int(payload["id"]), payload)
            return {"ok": bool(res), "investment": res}
        if act == "delete_investment":
            ok = db.delete_investment(int(payload["id"]))
            return {"ok": ok, "deleted_id": int(payload["id"])}
        if act == "sync_plaid":
            return sync_plaid_to_server_db(db)
        return {"error": f"Unknown action: {action}"}
    except Exception as exc:
        return {"error": str(exc)}


def execute_confirmed_action(db: FinanceDB, action_id: int) -> Dict[str, Any]:
    """Execute a previously staged pending_action after explicit user confirmation."""
    pa = db.get_pending_action(action_id)
    if not pa:
        return {"ok": False, "error": f"Pending action #{action_id} not found."}
    if pa["status"] != "pending":
        return {"ok": False, "error": f"Action #{action_id} is already {pa['status']}.", "action": pa}
    res = _exec_modify_app_data(db, pa["action"], pa["payload_json"])
    new_status = "confirmed" if res.get("ok") else "failed"
    updated = db.resolve_pending_action(action_id, new_status, json.dumps(res))
    return {"ok": bool(res.get("ok")), "result": res, "action": updated}


def cancel_pending_action(db: FinanceDB, action_id: int) -> Dict[str, Any]:
    """Cancel/reject a staged pending_action."""
    pa = db.get_pending_action(action_id)
    if not pa:
        return {"ok": False, "error": f"Pending action #{action_id} not found."}
    if pa["status"] != "pending":
        return {"ok": False, "error": f"Action #{action_id} is already {pa['status']}.", "action": pa}
    updated = db.resolve_pending_action(action_id, "cancelled", json.dumps({"cancelled": True}))
    return {"ok": True, "action": updated}


def confirm_all_pending_actions(db: FinanceDB, action_ids: Optional[List[int]] = None) -> Dict[str, Any]:
    """Confirm and execute a batch of pending actions (or all open pending actions) in chronological order."""
    pending = list(reversed(db.list_pending_actions(status="pending", limit=30)))
    id_filter = {int(x) for x in action_ids} if action_ids else None
    targets = [p for p in pending if id_filter is None or int(p["id"]) in id_filter]
    results = []
    ok_count = 0
    for p in targets:
        r = execute_confirmed_action(db, int(p["id"]))
        results.append(r)
        if r.get("ok"):
            ok_count += 1
    return {"ok": ok_count == len(targets) and len(targets) > 0, "confirmed_count": ok_count, "results": results}


def cancel_all_pending_actions(db: FinanceDB, action_ids: Optional[List[int]] = None) -> Dict[str, Any]:
    """Cancel a batch of pending actions (or all open pending actions)."""
    pending = db.list_pending_actions(status="pending", limit=30)
    id_filter = {int(x) for x in action_ids} if action_ids else None
    targets = [p for p in pending if id_filter is None or int(p["id"]) in id_filter]
    count = 0
    for p in targets:
        r = cancel_pending_action(db, int(p["id"]))
        if r.get("ok"):
            count += 1
    return {"ok": True, "cancelled_count": count}


def _call_gemini_with_tools(
    api_key: str,
    model: str,
    system_instruction: str,
    contents: List[Dict[str, Any]],
    thinking_level: str = "AUTO",
    timeout: float = 45.0,
) -> Tuple[Optional[Dict[str, Any]], str]:
    clean_model = (model or "gemini-4-hydrogen").strip()
    url = GEMINI_ENDPOINT_TMPL.format(model=clean_model, api_key=api_key.strip())
    gen_config: Dict[str, Any] = {
        "temperature": 0.4,
        "maxOutputTokens": 4096,
    }
    level = (thinking_level or "AUTO").upper().strip()
    if level in VALID_THINKING_LEVELS and level != "AUTO" and not clean_model.startswith("gemini-2."):
        gen_config["thinkingConfig"] = {"thinkingLevel": level}

    payload = {
        "system_instruction": {"parts": [{"text": system_instruction}]},
        "contents": contents,
        "tools": [{"functionDeclarations": TOOL_DECLARATIONS}],
        "generationConfig": gen_config,
    }
    data = json.dumps(payload).encode("utf-8")
    req = urllib.request.Request(
        url, data=data, headers={"Content-Type": "application/json"}, method="POST"
    )
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return json.loads(resp.read().decode("utf-8")), ""
    except urllib.error.HTTPError as exc:
        try:
            err_body = exc.read().decode("utf-8")
            err_json = json.loads(err_body)
            msg = err_json.get("error", {}).get("message", err_body[:240])
        except Exception:
            msg = f"HTTP {exc.code}: {exc.reason}"
        return None, f"Gemini API error ({exc.code}): {msg}"
    except Exception as exc:
        return None, f"Gemini request error: {exc}"


def _build_attachment_parts(attachments: Optional[List[Dict[str, Any]]]) -> List[Dict[str, Any]]:
    """Convert uploaded files (images, PDFs, text/CSV/JSON/code) into Gemini API parts."""
    import base64

    parts: List[Dict[str, Any]] = []
    if not attachments:
        return parts

    text_exts = {
        ".txt", ".md", ".csv", ".tsv", ".json", ".xml", ".yaml", ".yml",
        ".log", ".py", ".js", ".ts", ".kt", ".java", ".sql", ".html", ".css", ".rtf",
    }
    inline_mimes = {
        "application/pdf",
        "image/png", "image/jpeg", "image/jpg", "image/webp", "image/gif", "image/heic", "image/heif",
    }

    for att in attachments:
        name = str(att.get("name") or "attachment").strip()
        mime = str(att.get("mime_type") or "application/octet-stream").strip().lower()
        if mime == "image/jpg":
            mime = "image/jpeg"
        b64 = str(att.get("data_base64") or "").strip()
        saved_path = att.get("saved_path")
        raw_bytes: Optional[bytes] = None

        if b64:
            try:
                raw_bytes = base64.b64decode(b64)
            except Exception:
                raw_bytes = None
        elif saved_path and os.path.isfile(saved_path):
            try:
                with open(saved_path, "rb") as fh:
                    raw_bytes = fh.read()
                b64 = base64.b64encode(raw_bytes).decode("ascii")
            except Exception:
                raw_bytes = None

        if not raw_bytes:
            continue

        ext = os.path.splitext(name.lower())[1]
        is_inline = mime in inline_mimes or mime.startswith("image/")
        is_text = mime.startswith("text/") or mime in ("application/json", "application/xml", "application/csv") or ext in text_exts

        if is_inline:
            parts.append({"text": f"[User attached file: {name} ({mime}, {len(raw_bytes):,} bytes)]"})
            parts.append({"inlineData": {"mimeType": mime, "data": b64}})
        elif is_text:
            decoded = raw_bytes.decode("utf-8", errors="replace")
            truncated = len(decoded) > 40000
            snippet = decoded[:40000]
            note = " (truncated to first 40,000 chars; full file available in Python ATTACHMENTS)" if truncated else ""
            parts.append({"text": f"[Attached text file: {name}{note}]\n```\n{snippet}\n```"})
        else:
            # Best-effort UTF-8 decode if mostly printable, else pass inlineData
            try:
                decoded = raw_bytes.decode("utf-8")
                parts.append({"text": f"[Attached file: {name}]\n```\n{decoded[:40000]}\n```"})
            except UnicodeDecodeError:
                parts.append({"text": f"[User attached binary file: {name} ({mime}, {len(raw_bytes):,} bytes)]"})
                parts.append({"inlineData": {"mimeType": mime, "data": b64}})
    return parts


def run_coach_agent(
    user_message: str,
    chat_history: List[Dict[str, Any]],
    db: FinanceDB,
    snapshot_fn: Callable[[], Dict[str, Any]],
    settings: Dict[str, Any],
    attachments: Optional[List[Dict[str, Any]]] = None,
) -> Tuple[str, str, Dict[str, Any]]:
    """Run the multi-step tool-calling Coach Agent.

    Returns (reply_text, model_used, artifacts_dict).
    """
    api_key = (settings.get("gemini_api_key") or os.environ.get("GEMINI_API_KEY") or "").strip()
    model = (settings.get("gemini_model") or "gemini-3-flash-preview").strip()
    thinking_level = (settings.get("gemini_thinking_level") or "LOW").strip()
    snapshot = snapshot_fn()

    if not api_key:
        reply, used = chat_with_coach(user_message, chat_history, snapshot, settings)
        return reply, used, {"tool_steps": [], "visualizations": []}

    existing_pending = db.list_pending_actions(status="pending", limit=10)
    pending_ctx = ""
    if existing_pending:
        pending_lines = [
            f"- Action #{p['id']} [{p['action']}]: {p['summary']} (payload: {p['payload_json']})"
            for p in existing_pending
        ]
        pending_ctx = (
            "\n\nCURRENTLY PENDING USER CONFIRMATIONS (staged in earlier turns — ONLY resolve via resolve_pending_action if the user explicitly confirms or cancels them in this message):\n"
            + "\n".join(pending_lines)
        )

    system_prompt = (
        "You are Daikoku's fast, autonomous financial data-scientist & coach agent. "
        "You have direct access to tools to query the user's live SQLite database (query_database), "
        "execute sandboxed Python 3 code (run_python), run stochastic multi-year wealth forecasts (run_financial_forecast), "
        "render interactive HTML/SVG/Canvas/JS visualizations (render_visualization), "
        "and propose adding, modifying, or removing data in the system (modify_app_data). "
        "You can also natively read any attached images, PDFs, receipts, invoices, statements, CSVs, or text files.\n\n"
        "Guidelines:\n"
        "1. VISUALIZATIONS: Whenever creating a chart, plot, diagram, or visual table, ALWAYS call the `render_visualization` tool (or `emit_html` inside `run_python`). "
        "NEVER paste raw `<div>`, `<svg>`, `<canvas>`, `<style>`, or HTML code into your text reply — raw HTML in prose will NOT render as a chart!\n"
        "2. SPEED & ACCURACY: Answer straightforward questions directly from the provided live snapshot without unnecessary tool loops. "
        "Only call `query_database` or `run_python` when you need exact historical rows, record IDs, or custom statistical computations.\n"
        "3. DATA MODIFICATION CONFIRMATION POLICY (MANDATORY): Whenever the user asks to add, update, or remove ANY transaction, debt, budget, investment, or profile setting, "
        "first look up exact IDs/values with query_database if modifying/deleting, then call modify_app_data with a clear human-readable summary. "
        "modify_app_data stages the change for explicit confirmation — NEVER claim a staged change is already applied! Clearly summarize the exact proposed change(s) and ask the user to tap Confirm or reply 'confirm' to execute, or Cancel to discard. "
        "Only if the user explicitly replies confirming or cancelling a PREVIOUSLY pending action listed below, call resolve_pending_action.\n"
        "4. Never expose raw API keys or Plaid tokens.\n"
        "5. Keep your final text response concise, well-formatted Markdown, and grounded in exact numbers.\n\n"
        + build_financial_context_text(snapshot)
        + pending_ctx
    )

    contents: List[Dict[str, Any]] = []
    for msg in chat_history[-8:]:
        if str(msg.get("model") or "").strip().lower() in ("local-fallback", "error"):
            continue
        role = "model" if msg.get("role") == "assistant" else "user"
        txt = str(msg.get("content") or "").strip()
        if not txt:
            continue
        if contents and contents[-1]["role"] == role:
            contents[-1]["parts"].append({"text": txt})
        else:
            contents.append({"role": role, "parts": [{"text": txt}]})

    user_parts: List[Dict[str, Any]] = _build_attachment_parts(attachments)
    user_parts.append({"text": user_message or "Please analyze the attached file(s)."})
    if contents and contents[-1]["role"] == "user":
        contents[-1]["parts"].extend(user_parts)
    else:
        contents.append({"role": "user", "parts": user_parts})

    tool_steps: List[Dict[str, Any]] = []
    visualizations: List[Dict[str, Any]] = []
    staged_actions: List[Dict[str, Any]] = []
    turn_created_action_ids = set()

    # Fast primary model first (gemini-3-flash-preview responds in ~1-2s with LOW thinking) + independent fallbacks
    fallback_pool = (
        "gemini-3-flash-preview",
        "gemini-3.5-flash-lite",
        "gemini-flash-lite-latest",
        "gemini-4-hydrogen",
    )
    model_candidates = _order_candidates_with_cooldown([model] + [m for m in fallback_pool if m != model])

    for _step in range(6):
        body, err = None, ""
        used_model = model
        for cand in list(model_candidates):
            # Use LOW thinking by default on Gemini 3/4 for snappy ~1.5-3s replies (unless user explicitly requested HIGH/MEDIUM)
            eff_level = thinking_level.upper().strip()
            if eff_level in ("", "AUTO"):
                eff_level = "LOW"
            cand_thinking = eff_level if (cand.startswith("gemini-3") or cand.startswith("gemini-4")) else "AUTO"
            body, err = _call_gemini_with_tools(
                api_key, cand, system_prompt, contents, thinking_level=cand_thinking, timeout=16.0
            )
            if body and not err:
                used_model = cand
                model = cand
                _clear_model_cooldown(cand)
                if model_candidates[0] != cand:
                    model_candidates = [cand] + [m for m in model_candidates if m != cand]
                break
            if err and ("503" in err or "429" in err or "404" in err or "timed out" in err.lower() or "high demand" in err.lower()):
                _mark_model_cooldown(cand)
                time.sleep(0.15)
                continue
            break

        if err or not body:
            short_err = (err or "Unknown API error").splitlines()[0][:200]
            return (
                f"I couldn't reach Gemini right now to answer your message ({short_err}). "
                "Please wait a few seconds and try again."
            ), "error", {
                "tool_steps": tool_steps,
                "visualizations": visualizations,
                "pending_actions": staged_actions,
            }

        candidates = body.get("candidates") or []
        if not candidates:
            break
        model_content = candidates[0].get("content") or {}
        parts = model_content.get("parts") or []
        contents.append({"role": "model", "parts": parts})

        fn_calls = [p["functionCall"] for p in parts if isinstance(p, dict) and p.get("functionCall")]
        if not fn_calls:
            raw_text = "".join(p.get("text", "") for p in parts if not p.get("thought")).strip()
            # Safety net: promote any inline raw HTML/SVG charts to proper sandboxed visualizations!
            final_text = _extract_inline_html_visualizations(raw_text, visualizations)
            if not final_text and visualizations:
                final_text = f"Here is your visualization ({visualizations[-1]['title']})."
            return final_text or "Done.", model, {
                "tool_steps": tool_steps,
                "visualizations": visualizations,
                "pending_actions": staged_actions,
            }

        # Execute every requested tool call
        response_parts = []
        for fc in fn_calls:
            name = fc.get("name", "")
            args = fc.get("args") or {}
            if name == "query_database":
                sql = str(args.get("sql") or "")
                res = _exec_query_database(db.db_path, sql)
                tool_steps.append(
                    {
                        "tool": "query_database",
                        "summary": f"SQL ({res.get('row_count', 0)} rows)" if "error" not in res else f"SQL error",
                        "input": sql,
                        "output": json.dumps(res, indent=2)[:1200],
                    }
                )
            elif name == "run_python":
                code = str(args.get("code") or "")
                purpose = str(args.get("purpose") or "Python script")
                res = _exec_run_python(db.db_path, code, visualizations, attachments=attachments)
                tool_steps.append(
                    {
                        "tool": "run_python",
                        "summary": f"{purpose} ({res.get('duration_sec', 0)}s)",
                        "input": code,
                        "output": (res.get("stdout") or res.get("stderr") or res.get("error") or "")[:1200],
                    }
                )
            elif name == "render_visualization":
                title = str(args.get("title") or "Interactive Visualization")
                html = str(args.get("html") or "")
                height = max(220, min(680, int(args.get("height") or 360)))
                if html.strip():
                    visualizations.append({"title": title, "html": _wrap_viz_html(html), "height": height})
                res = {"ok": True, "rendered": title}
                tool_steps.append(
                    {
                        "tool": "render_visualization",
                        "summary": f"Rendered: {title}",
                        "input": title,
                        "output": f"{len(html)} chars HTML",
                    }
                )
            elif name == "run_financial_forecast":
                cur_snap = snapshot_fn()
                res = run_financial_forecast(
                    cur_snap,
                    years=int(args.get("years") or 5),
                    extra_monthly_override=args.get("extra_monthly"),
                    spend_cut_monthly=float(args.get("spend_cut_monthly") or 0.0),
                    expected_return_pct=float(args.get("expected_return_pct") or 8.0),
                    inflation_pct=float(args.get("inflation_pct") or 3.0),
                    real_dollars=bool(args.get("real_dollars", True)),
                )
                # Compact timeline for model context (keep yearly points + milestones + end)
                compact = {
                    "years": res["years"],
                    "real_dollars": res["real_dollars"],
                    "start": res["start"],
                    "end": res["end"],
                    "milestones": res["milestones"],
                    "yearly_points": [p for p in res["timeline"] if p["month"] % 12 == 0],
                }
                res = compact
                tool_steps.append(
                    {
                        "tool": "run_financial_forecast",
                        "summary": f"{compact['years']}yr Monte Carlo (P50: ${compact['end']['p50']:,.0f})",
                        "input": json.dumps(args),
                        "output": json.dumps(compact["milestones"]),
                    }
                )
            elif name == "modify_app_data":
                act = str(args.get("action") or "").strip().lower()
                p_json = str(args.get("payload_json") or "{}")
                summ = str(args.get("summary") or f"{act}: {p_json[:120]}").strip()
                if act not in VALID_MODIFY_ACTIONS:
                    res = {"error": f"Unsupported action '{act}'. Valid: {sorted(VALID_MODIFY_ACTIONS)}"}
                else:
                    try:
                        json.loads(p_json)
                        pa = db.create_pending_action(act, summ, p_json)
                        turn_created_action_ids.add(int(pa["id"]))
                        staged_actions.append(pa)
                        res = {
                            "status": "pending_confirmation",
                            "action_id": pa["id"],
                            "action": act,
                            "summary": summ,
                            "instruction": "Staged for explicit user confirmation. Tell the user the exact details and ask them to click Confirm or reply 'confirm' before it executes.",
                        }
                    except Exception as exc:
                        res = {"error": f"Invalid payload_json: {exc}"}
                tool_steps.append(
                    {
                        "tool": "modify_app_data",
                        "summary": f"Staged for confirm: {summ[:60]}",
                        "input": p_json,
                        "output": json.dumps(res)[:600],
                    }
                )
            elif name == "resolve_pending_action":
                aid = int(args.get("action_id") or 0)
                dec = str(args.get("decision") or "").strip().lower()
                if aid in turn_created_action_ids:
                    res = {"ok": False, "error": "Blocked: cannot confirm an action staged in the same turn. Wait for explicit user confirmation."}
                elif dec == "confirm":
                    res = execute_confirmed_action(db, aid)
                elif dec in ("cancel", "reject", "decline"):
                    res = cancel_pending_action(db, aid)
                else:
                    res = {"ok": False, "error": f"Invalid decision '{dec}'. Use 'confirm' or 'cancel'."}
                tool_steps.append(
                    {
                        "tool": "resolve_pending_action",
                        "summary": f"{dec.title()} action #{aid}",
                        "input": json.dumps(args),
                        "output": json.dumps(res)[:600],
                    }
                )
            else:
                res = {"error": f"Unknown tool: {name}"}

            response_parts.append({"functionResponse": {"name": name, "response": res}})

        contents.append({"role": "user", "parts": response_parts})

    if staged_actions:
        summary_lines = "\n".join(f"- {a['summary']}" for a in staged_actions)
        fallback_msg = f"I've staged the following change(s) for your confirmation:\n\n{summary_lines}\n\nTap **Confirm** below to apply, or **Cancel** to discard."
    else:
        fallback_msg = "Completed analysis."
    return fallback_msg, model, {
        "tool_steps": tool_steps,
        "visualizations": visualizations,
        "pending_actions": staged_actions,
    }
