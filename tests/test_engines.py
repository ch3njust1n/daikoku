"""Unit and integration tests for BudgetPilot engines, SQLite DB, regression, and webhook parser."""

from datetime import date, timedelta
import io
import json
import os
import tempfile
import unittest

from analytics import fit_ridge_multiple_regression, run_spending_analytics
from app import build_full_snapshot, make_handler, parse_csv_transactions
from db import FinanceDB, infer_category
from email_scraper import parse_card_alert_email
from finance_engine import (
    US_STATES,
    calculate_paycheck,
    calculate_rent_affordability,
    compare_debt_strategies,
    simulate_debt_strategy,
)
from gemini_client import chat_with_coach, generate_daily_summary
from notifications import dispatch_purchase_alert, parse_android_notification


class TestPaycheckEngine(unittest.TestCase):
    def test_all_states_supported(self):
        self.assertGreaterEqual(len(US_STATES), 51)
        for st in ("CA", "TX", "NY", "FL", "WA", "IL", "MA", "DC"):
            res = calculate_paycheck({"gross_annual": 80000, "state": st, "pay_frequency": "biweekly"})
            self.assertGreater(res["net_per_paycheck"], 1500)
            self.assertLess(res["net_annual"], 80000)

    def test_no_tax_state_higher_take_home_than_ca(self):
        tx = calculate_paycheck({"gross_annual": 90000, "state": "TX", "pay_frequency": "biweekly"})
        ca = calculate_paycheck({"gross_annual": 90000, "state": "CA", "pay_frequency": "biweekly"})
        self.assertEqual(tx["breakdown_annual"]["state_tax"], 0.0)
        self.assertGreater(ca["breakdown_annual"]["state_tax"], 3000.0)
        self.assertGreater(tx["net_annual"], ca["net_annual"])

    def test_hourly_and_biweekly_bonus_paychecks(self):
        res = calculate_paycheck(
            {
                "pay_type": "hourly",
                "hourly_rate": 35.0,
                "hours_per_week": 40,
                "pay_frequency": "biweekly",
                "state": "CO",
            }
        )
        self.assertAlmostEqual(res["gross_annual"], 72800.0, places=2)
        self.assertAlmostEqual(res["monthly_net_budget_base"], res["net_per_paycheck"] * 2.0, places=1)
        self.assertGreater(res["extra_paychecks_annual"], 3500.0)

    def test_401k_does_not_reduce_fica_but_health_does(self):
        base = calculate_paycheck({"gross_annual": 80000, "state": "TX", "retirement_401k_pct": 0, "health_insurance_per_paycheck": 0})
        with_401k = calculate_paycheck({"gross_annual": 80000, "state": "TX", "retirement_401k_pct": 10, "health_insurance_per_paycheck": 0})
        with_health = calculate_paycheck({"gross_annual": 80000, "state": "TX", "retirement_401k_pct": 0, "health_insurance_per_paycheck": 150})
        self.assertAlmostEqual(base["breakdown_annual"]["fica_tax"], with_401k["breakdown_annual"]["fica_tax"], places=2)
        self.assertLess(with_health["breakdown_annual"]["fica_tax"], base["breakdown_annual"]["fica_tax"])


class TestDebtAndRentEngines(unittest.TestCase):
    def setUp(self):
        self.debts = [
            {"id": 1, "name": "Card A", "balance": 6000, "apr": 26.0, "min_payment": 180},
            {"id": 2, "name": "Card B", "balance": 2000, "apr": 15.0, "min_payment": 70},
            {"id": 3, "name": "Loan C", "balance": 8000, "apr": 7.5, "min_payment": 220},
        ]

    def test_avalanche_beats_snowball_and_minimums(self):
        cmp = compare_debt_strategies(self.debts, extra_monthly=400.0)
        self.assertLess(cmp["avalanche"]["total_interest"], cmp["minimums_only"]["total_interest"])
        self.assertLessEqual(cmp["avalanche"]["total_interest"], cmp["snowball"]["total_interest"])
        self.assertLess(cmp["avalanche"]["months"], cmp["minimums_only"]["months"])

    def test_zero_debts_handled_cleanly(self):
        sim = simulate_debt_strategy([], extra_monthly=300)
        self.assertTrue(sim["debt_free"])
        self.assertEqual(sim["months"], 0)

    def test_rent_tiers_monotonic_and_danger_detection(self):
        pc = calculate_paycheck({"gross_annual": 75000, "state": "CA", "pay_frequency": "biweekly"})
        rent_ok = calculate_rent_affordability(pc, self.debts, candidate_rent=1300)
        tiers = rent_ok["tiers"]
        self.assertLessEqual(tiers["debt_crusher_rent"], tiers["balanced_rent"])
        self.assertLessEqual(tiers["balanced_rent"], tiers["hard_ceiling_rent"])

        rent_high = calculate_rent_affordability(pc, self.debts, candidate_rent=4200)
        self.assertEqual(rent_high["candidate"]["verdict"], "danger")
        self.assertLess(rent_high["candidate"]["monthly_surplus"], 0)


class TestRegressionAnalytics(unittest.TestCase):
    def test_ridge_regression_recovers_weekend_lift(self):
        # Synthetic dataset: base=$20/day + $35/day on weekends
        X = []
        y = []
        for i in range(40):
            is_wk = 1.0 if (i % 7 in (4, 5, 6)) else 0.0
            X.append([1.0, i / 39.0, is_wk, 0.0])
            y.append(20.0 + 35.0 * is_wk)
        res = fit_ridge_multiple_regression(X, y, ridge_lambda=0.05)
        self.assertGreater(res["r_squared"], 0.98)
        self.assertAlmostEqual(res["beta"][0], 20.0, delta=1.0)
        self.assertAlmostEqual(res["beta"][2], 35.0, delta=1.5)

    def test_full_analytics_and_debt_recommendations(self):
        today = date(2026, 12, 15)
        txs = []
        for i in range(30):
            d = today - timedelta(days=i)
            is_wk = d.weekday() in (4, 5, 6)
            txs.append(
                {
                    "date": d.isoformat(),
                    "merchant": "Dining Spot",
                    "category": "Dining Out",
                    "amount": 55.0 if is_wk else 15.0,
                    "tx_type": "expense",
                }
            )
        budgets = [{"category": "Dining Out", "monthly_limit": 250.0, "kind": "discretionary"}]
        debts = [{"id": 1, "name": "Card", "balance": 5000, "apr": 24.0, "min_payment": 150}]
        pc = calculate_paycheck({"gross_annual": 75000, "state": "TX"})
        an = run_spending_analytics(txs, budgets, debts, pc, {"extra_debt_payment": 200}, as_of=today)

        self.assertGreater(an["regression_model"]["coefficients"]["weekend_lift_daily"], 25.0)
        self.assertEqual(an["category_forecasts"][0]["category"], "Dining Out")
        self.assertEqual(an["category_forecasts"][0]["status"], "over_pace")
        self.assertGreater(len(an["optimization"]["top_recommendations"]), 0)
        self.assertGreater(an["optimization"]["top_recommendations"][0]["debt_months_saved"], 0)


class TestAndroidNotificationsAndDB(unittest.TestCase):
    def test_android_notification_parsing(self):
        cases = [
            ("Google Wallet: You spent $18.45 at Chipotle Mexican Grill with card 4242", 18.45, "Dining Out"),
            ("Chase: A $64.20 charge at TRADER JOE'S #124 was authorized.", 64.20, "Groceries"),
            ("Amex: $31.50 purchase at DoorDash on your card", 31.50, "Delivery & Coffee"),
            ("Capital One: $129.99 transaction at Amazon.com", 129.99, "Shopping"),
        ]
        for raw, exp_amt, exp_cat in cases:
            parsed = parse_android_notification(raw)
            self.assertAlmostEqual(parsed["amount"], exp_amt, places=2)
            self.assertEqual(parsed["category"], exp_cat)

    def test_db_lifecycle_csv_and_local_ai(self):
        with tempfile.TemporaryDirectory() as tmpdir:
            db = FinanceDB(os.path.join(tmpdir, "test.db"))
            snap = build_full_snapshot(db)
            self.assertEqual(snap["profile"]["is_demo_data"], 1)
            self.assertGreater(len(snap["debts"]), 0)

            # CSV import
            csv_data = "Date,Description,Amount\n2026-12-01,Starbucks Coffee,-7.45\n2026-12-02,Shell Gas Station,45.00\n"
            parsed = parse_csv_transactions(csv_data)
            self.assertEqual(len(parsed), 2)
            self.assertEqual(parsed[0]["category"], "Delivery & Coffee")
            self.assertEqual(parsed[1]["category"], "Transportation")

            # Add transaction & dispatch alert (logged locally since ntfy disabled)
            tx = db.add_transaction({"merchant": "DoorDash", "amount": 42.0, "category": "Auto"})
            self.assertEqual(tx["category"], "Delivery & Coffee")
            snap2 = build_full_snapshot(db)
            alert = dispatch_purchase_alert(db, tx, snap2["analytics"])
            self.assertEqual(alert["status"], "logged")

            # Local fallback chat & summary
            reply, model = chat_with_coach("How much rent can I afford?", [], snap2, db.get_settings())
            self.assertEqual(model, "local-fallback")
            self.assertIn("Debt-Crusher Rent", reply)

            summary, smodel = generate_daily_summary(snap2, db.get_settings())
            self.assertEqual(smodel, "local-fallback")
            self.assertIn("Today's Pulse", summary)

            # Wipe demo data
            db.wipe_demo_for_fresh_start()
            self.assertEqual(len(db.list_debts()), 0)
            self.assertEqual(len(db.list_transactions()), 0)
            self.assertEqual(db.get_profile()["is_demo_data"], 0)


class _FakeSocket:
    def __init__(self, raw_request: bytes):
        self._rfile = io.BytesIO(raw_request)
        self._wfile = io.BytesIO()

    def makefile(self, mode: str, *args, **kwargs):
        return self._rfile if "r" in mode else self._wfile

    def sendall(self, data: bytes):
        self._wfile.write(data)

    def close(self):
        pass


class _DummyServer:
    server_name = "127.0.0.1"
    server_port = 8765


class TestHTTPAPI(unittest.TestCase):
    def setUp(self):
        self.tmpdir = tempfile.TemporaryDirectory()
        self.db = FinanceDB(os.path.join(self.tmpdir.name, "http_test.db"))
        os.environ["QUIET_LOGS"] = "1"
        self.handler_cls = make_handler(self.db, 8765)

    def tearDown(self):
        self.tmpdir.cleanup()

    def _req(self, method: str, path: str, body=None, headers=None, client_ip: str = "127.0.0.1"):
        hdrs = {"Host": "127.0.0.1:8765"}
        hdrs.update(headers or {})
        payload = b""
        if body is not None:
            payload = json.dumps(body).encode("utf-8")
            hdrs["Content-Type"] = "application/json"
            hdrs["Content-Length"] = str(len(payload))
        header_lines = "".join(f"{k}: {v}\r\n" for k, v in hdrs.items())
        raw_req = f"{method} {path} HTTP/1.1\r\n{header_lines}\r\n".encode("utf-8") + payload
        sock = _FakeSocket(raw_req)
        self.handler_cls(sock, (client_ip, 55555), _DummyServer())
        raw_resp = sock._wfile.getvalue().decode("utf-8", errors="replace")
        head, _, resp_body = raw_resp.partition("\r\n\r\n")
        status_line = head.splitlines()[0]
        status_code = int(status_line.split()[1])
        self._last_headers = head
        return status_code, resp_body

    def test_static_and_api_end_to_end(self):
        for static_path in ("/", "/styles.css", "/app.js", "/manifest.json"):
            code, raw = self._req("GET", static_path)
            self.assertEqual(code, 200, f"Failed GET {static_path}")
            self.assertGreater(len(raw), 50)

        code, raw = self._req("GET", "/api/dashboard")
        self.assertEqual(code, 200)
        dash = json.loads(raw)
        self.assertGreater(dash["paycheck"]["net_per_paycheck"], 1000)
        self.assertGreater(dash["debt_comparison"]["total_debt"], 0)
        self.assertIn("equation", dash["analytics"]["regression_model"])

        # Log transaction -> live regression + alert
        code, raw = self._req("POST", "/api/transactions", {"merchant": "Chipotle", "amount": 16.50, "category": "Auto"})
        self.assertEqual(code, 201)
        tx_res = json.loads(raw)
        self.assertEqual(tx_res["transaction"]["category"], "Dining Out")
        self.assertIn("alert", tx_res)

        # Android webhook with token verification
        token = dash["settings"]["webhook_token"]
        code_bad, _ = self._req("POST", "/api/webhook/transaction", {"raw_text": "Paid $12.00 at Starbucks"})
        self.assertEqual(code_bad, 401)
        code_ok, raw_ok = self._req(
            "POST",
            "/api/webhook/transaction",
            {"raw_text": "Google Wallet: Paid $19.25 at Trader Joe's with card 4242"},
            headers={"X-Webhook-Token": token},
        )
        self.assertEqual(code_ok, 201)
        self.assertEqual(json.loads(raw_ok)["transaction"]["category"], "Groceries")

        # Chat + Daily Summary endpoints
        code, raw = self._req("POST", "/api/chat", {"message": "What is my paycheck after taxes?"})
        self.assertEqual(code, 200)
        self.assertIn("Estimated Net Paycheck", json.loads(raw)["reply"]["content"])

        code, raw = self._req("POST", "/api/summaries/generate", {"push_to_phone": False})
        self.assertEqual(code, 200)
        self.assertIn("Today's Pulse", json.loads(raw)["summary"]["content"])

        # Email alert parser & import endpoint
        tx_parsed = parse_card_alert_email(
            "Your $41.20 transaction with CHIPOTLE MEXICAN GRILL",
            "You made a $41.20 transaction with CHIPOTLE MEXICAN GRILL on your Chase card ending in 4242.",
            sender="no.reply.alerts@chase.com",
        )
        self.assertEqual(tx_parsed["kind"], "transaction")
        self.assertAlmostEqual(tx_parsed["amount"], 41.20, places=2)
        self.assertEqual(tx_parsed["category"], "Dining Out")
        self.assertEqual(tx_parsed["card_last4"], "4242")

        bal_parsed = parse_card_alert_email(
            "Your Chase daily balance alert",
            "Your current balance is $6,420.55 on account ending in 4242.",
            sender="no.reply.alerts@chase.com",
        )
        self.assertEqual(bal_parsed["kind"], "balance")
        self.assertAlmostEqual(bal_parsed["balance"], 6420.55, places=2)
        self.assertEqual(bal_parsed["card_last4"], "4242")

        code, raw = self._req(
            "POST",
            "/api/email/test-parse",
            {
                "subject": "Your $29.15 transaction with TRADER JOE'S",
                "body": "You made a $29.15 transaction with TRADER JOE'S on your Chase card ending in 4242.",
                "import_now": True,
            },
        )
        self.assertEqual(code, 200)
        em_res = json.loads(raw)
        self.assertEqual(em_res["transaction"]["category"], "Groceries")

    def test_grouped_confirmations_rent_sync_and_chat_dedup(self):
        # 1. Chat deduplication by client_msg_id and by identical rapid resend
        code1, raw1 = self._req(
            "POST",
            "/api/chat",
            {"message": "What is my paycheck after taxes?", "client_msg_id": "req-uuid-1"},
        )
        self.assertEqual(code1, 200)
        self.assertFalse(json.loads(raw1).get("deduplicated", False))

        # Exact same client_msg_id should deduplicate cleanly
        code2, raw2 = self._req(
            "POST",
            "/api/chat",
            {"message": "What is my paycheck after taxes?", "client_msg_id": "req-uuid-1"},
        )
        self.assertEqual(code2, 200)
        self.assertTrue(json.loads(raw2).get("deduplicated", False))

        # Different client_msg_id but identical text within 90s should also deduplicate
        code3, raw3 = self._req(
            "POST",
            "/api/chat",
            {"message": "What is my paycheck after taxes?", "client_msg_id": "req-uuid-2"},
        )
        self.assertEqual(code3, 200)
        self.assertTrue(json.loads(raw3).get("deduplicated", False))

        user_msgs = [m for m in self.db.list_chat_messages(50) if m["role"] == "user"]
        self.assertEqual(len(user_msgs), 1)

        # 2. Single update_profile confirmation auto-syncs Housing & Rent budget + payoff_plan_json
        self.db.update_settings(
            {
                "payoff_plan_json": json.dumps({"est_rent": 1800, "est_utilities": 175, "strategy": "avalanche"}),
            }
        )
        a1 = self.db.create_pending_action(
            "update_profile",
            "Update rent to $2,450/mo and utilities to $210/mo",
            json.dumps({"candidate_rent": 2450, "utilities_monthly": 210}),
        )
        a2 = self.db.create_pending_action(
            "set_budget",
            "Reduce Transportation to $50/mo",
            json.dumps({"category": "Transportation", "monthly_limit": 50, "kind": "essential"}),
        )

        # Confirm all in a single grouped call
        code_ok, raw_ok = self._req(
            "POST",
            "/api/agent/actions/confirm-all",
            {"ids": [a1["id"], a2["id"]]},
        )
        self.assertEqual(code_ok, 200)
        res_ok = json.loads(raw_ok)
        self.assertEqual(res_ok["confirmed_count"], 2)

        prof = self.db.get_profile()
        self.assertAlmostEqual(prof["candidate_rent"], 2450.0, places=2)
        self.assertAlmostEqual(prof["utilities_monthly"], 210.0, places=2)
        budgets = {b["category"]: b["monthly_limit"] for b in self.db.list_budgets()}
        self.assertAlmostEqual(budgets["Housing & Rent"], 2450.0, places=2)
        self.assertAlmostEqual(budgets["Utilities"], 210.0, places=2)
        self.assertAlmostEqual(budgets["Transportation"], 50.0, places=2)
        plan = json.loads(self.db.get_settings()["payoff_plan_json"])
        self.assertAlmostEqual(plan["est_rent"], 2450.0, places=2)
        self.assertAlmostEqual(plan["est_utilities"], 210.0, places=2)

        # 3. Cancel-all endpoint
        a3 = self.db.create_pending_action("delete_budget", "Remove Insurance", json.dumps({"category": "Insurance"}))
        a4 = self.db.create_pending_action("set_budget", "Set Other to $25", json.dumps({"category": "Other", "monthly_limit": 25}))
        code_c, raw_c = self._req(
            "POST",
            "/api/agent/actions/cancel-all",
            {"ids": [a3["id"], a4["id"]]},
        )
        self.assertEqual(code_c, 200)
        self.assertEqual(json.loads(raw_c)["cancelled_count"], 2)
        self.assertEqual(len(self.db.list_pending_actions(status="pending")), 0)

    def test_security_hardening_and_sandbox_isolation(self):
        import stat
        import coach_agent

        token = self.db.get_settings()["webhook_token"]

        # 1. File permissions restricted to owner-only (0600)
        mode = stat.S_IMODE(os.stat(self.db.db_path).st_mode)
        self.assertEqual(mode, 0o600)

        # 2. Untrusted LAN IP (non-loopback, non-Tailscale) is rejected with 403
        code_lan, _ = self._req("GET", "/api/dashboard", client_ip="192.168.1.99")
        self.assertEqual(code_lan, 403)

        # 3. Tailscale peer MUST authenticate with X-Webhook-Token
        code_ts_unauth, _ = self._req("GET", "/api/dashboard", client_ip="100.121.57.83")
        self.assertEqual(code_ts_unauth, 401)
        code_ts_ok, _ = self._req(
            "GET",
            "/api/dashboard",
            headers={"X-Webhook-Token": token},
            client_ip="100.121.57.83",
        )
        self.assertEqual(code_ts_ok, 200)

        # 4. Malicious cross-origin website is blocked (no wildcard CORS!)
        code_evil, _ = self._req("GET", "/api/dashboard", headers={"Origin": "https://evil.example.com"})
        self.assertEqual(code_evil, 403)
        self.assertNotIn("Access-Control-Allow-Origin: *", self._last_headers)

        code_local_origin, _ = self._req("GET", "/api/dashboard", headers={"Origin": "http://127.0.0.1:8790"})
        self.assertEqual(code_local_origin, 200)
        self.assertIn("Access-Control-Allow-Origin: http://127.0.0.1:8790", self._last_headers)

        # 5. SSRF protection on /api/notifications/test
        code_ssrf, _ = self._req(
            "POST",
            "/api/notifications/test",
            {"ntfy_server": "http://169.254.169.254/latest/meta-data"},
        )
        self.assertEqual(code_ssrf, 400)

        # 6. Agent query_database blocks secret tables (settings, plaid_items)
        self.assertIn("error", coach_agent._exec_query_database(self.db.db_path, "SELECT * FROM settings"))
        self.assertIn("error", coach_agent._exec_query_database(self.db.db_path, "SELECT * FROM plaid_items"))
        ok_sql = coach_agent._exec_query_database(self.db.db_path, "SELECT count(*) AS n FROM debts")
        self.assertNotIn("error", ok_sql)

        # 7. Agent run_python sandbox physically isolates secrets & strips env
        viz = []
        py_res = coach_agent._exec_run_python(
            self.db.db_path,
            'import os\nprint("n=", query("SELECT count(*) AS n FROM debts")[0]["n"])\n'
            'try:\n  query("SELECT * FROM settings")\n  print("LEAK")\n'
            'except Exception:\n  print("NO_SETTINGS")\n'
            'print("HAS_GEMINI_ENV=", "GEMINI_API_KEY" in os.environ)\n',
            viz,
        )
        self.assertEqual(py_res["exit_code"], 0)
        self.assertIn("NO_SETTINGS", py_res["stdout"])
        self.assertIn("HAS_GEMINI_ENV= False", py_res["stdout"])
        self.assertNotIn("LEAK", py_res["stdout"])

        # 8. Model cooldown circuit-breaker puts degraded models at the back
        coach_agent._mark_model_cooldown("gemini-4-hydrogen", seconds=60.0)
        ordered = coach_agent._order_candidates_with_cooldown(["gemini-4-hydrogen", "gemini-3-flash-preview"])
        self.assertEqual(ordered[0], "gemini-3-flash-preview")
        coach_agent._clear_model_cooldown("gemini-4-hydrogen")

    def test_weekly_report_html_extraction_and_multimodal_attachments(self):
        import base64
        import coach_agent

        # 1. Weekly Spending & Habit Deviation Report endpoint
        code_w, raw_w = self._req("POST", "/api/reports/weekly/generate", {})
        self.assertEqual(code_w, 200)
        w_res = json.loads(raw_w)
        self.assertTrue(w_res["ok"])
        self.assertIn("week_start", w_res["report"])
        self.assertIn("debt_free_delay_months", w_res["report"])

        code_wg, raw_wg = self._req("GET", "/api/reports/weekly")
        self.assertEqual(code_wg, 200)
        self.assertEqual(len(json.loads(raw_wg)["reports"]), 1)

        # 2. Inline raw HTML/SVG safety-net extractor
        raw_prose = (
            "### Chart\nHere is your chart:\n\n"
            '<div style="background:#111317;padding:16px;"><h3>Debt vs Savings</h3>'
            '<svg viewBox="0 0 200 100"><polyline points="0,80 100,40 200,10"/></svg></div>\n\nDone!'
        )
        vizs = []
        cleaned = coach_agent._extract_inline_html_visualizations(raw_prose, vizs)
        self.assertEqual(len(vizs), 1)
        self.assertEqual(vizs[0]["title"], "Debt vs Savings")
        self.assertNotIn("<svg", cleaned)
        self.assertIn("Done!", cleaned)

        # 3. Multimodal chat attachments (text CSV + PDF + PNG)
        csv_b64 = base64.b64encode(b"date,merchant,amount\n2026-12-12,Coffee,5.50\n").decode("ascii")
        pdf_b64 = base64.b64encode(b"%PDF-1.4\n1 0 obj\n<<>>\nendobj\n%%EOF\n").decode("ascii")
        png_b64 = base64.b64encode(
            b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR\x00\x00\x00\x01\x00\x00\x00\x01\x08\x02\x00\x00\x00\x90wS\xde"
        ).decode("ascii")

        parts = coach_agent._build_attachment_parts(
            [
                {"name": "spend.csv", "mime_type": "text/csv", "data_base64": csv_b64},
                {"name": "invoice.pdf", "mime_type": "application/pdf", "data_base64": pdf_b64},
                {"name": "receipt.png", "mime_type": "image/png", "data_base64": png_b64},
            ]
        )
        inline_mimes = [p["inlineData"]["mimeType"] for p in parts if "inlineData" in p]
        self.assertIn("application/pdf", inline_mimes)
        self.assertIn("image/png", inline_mimes)
        self.assertTrue(any("Coffee,5.50" in p.get("text", "") for p in parts))

        code_c, raw_c = self._req(
            "POST",
            "/api/chat",
            {
                "message": "Summarize this receipt",
                "client_msg_id": "att-test-1",
                "attachments": [{"name": "spend.csv", "mime_type": "text/csv", "data_base64": csv_b64}],
            },
        )
        self.assertEqual(code_c, 200)
        msgs = json.loads(raw_c)["messages"]
        user_msg = next(m for m in reversed(msgs) if m["role"] == "user")
        art = json.loads(user_msg["artifacts_json"])
        self.assertEqual(len(art["attachments"]), 1)
        att_url = art["attachments"][0]["url"]

        # Attachment served back cleanly (and cleaned up after test)
        code_a, raw_a = self._req("GET", att_url)
        self.assertEqual(code_a, 200)
        self.assertIn("Coffee,5.50", raw_a)
        att_id = art["attachments"][0]["id"]
        att_path = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "attachments", att_id)
        if os.path.exists(att_path):
            os.unlink(att_path)

        # 4. Multi-chat thread CRUD (create, rename, isolate messages, delete)
        code_t1, raw_t1 = self._req("POST", "/api/chats", {"title": "Tax Planning"})
        self.assertEqual(code_t1, 201)
        t1_id = json.loads(raw_t1)["thread_id"]

        code_ren, raw_ren = self._req("PUT", f"/api/chats/{t1_id}", {"title": "2026 Tax Strategy"})
        self.assertEqual(code_ren, 200)
        self.assertEqual(json.loads(raw_ren)["thread"]["title"], "2026 Tax Strategy")

        # Messages in new thread start empty and stay isolated from Main Chat
        code_g, raw_g = self._req("GET", f"/api/chat?thread_id={t1_id}")
        self.assertEqual(code_g, 200)
        self.assertEqual(len(json.loads(raw_g)["messages"]), 0)

        code_del, raw_del = self._req("DELETE", f"/api/chats/{t1_id}")
        self.assertEqual(code_del, 200)
        self.assertTrue(json.loads(raw_del)["deleted"])

    def test_email_debt_payment_and_plaid_settlement_no_double_count(self):
        from email_scraper import parse_card_alert_email

        # 1. Parse real Chase scheduled payment email
        p = parse_card_alert_email(
            subject="Your credit card payment is scheduled",
            body=(
                "Payment scheduled Thank you for scheduling your credit card payment "
                "Here are the details of your payment: Account Chase Sapphire Preferred Visa(...5238) "
                "Amount $2,693.00 Payment authorized on Dec 16, 2026 Effective date Dec 16, 2026"
            ),
            sender="Chase <no.reply.alerts@chase.com>",
            email_date="2026-12-16",
        )
        self.assertIsNotNone(p)
        self.assertEqual(p["kind"], "debt_payment")
        self.assertAlmostEqual(p["amount"], 2693.00, places=2)
        self.assertEqual(p["card_last4"], "5238")
        self.assertEqual(p["date"], "2026-12-16")

        # 2. Real Chase statement-ready email must NOT parse as payment or grab minimum payment due ($539)
        st = parse_card_alert_email(
            subject="Your credit card statement is available",
            body=(
                "Statement ready Your credit card statement is available Account Chase Credit Card (...5238) "
                "Due date 01/12/2027 Minimum payment due $539.00 Statement balance $16406.90 "
                "Auto-pay enabled We'll pay the amount you scheduled from your account."
            ),
            sender="Chase <no.reply.alerts@chase.com>",
            email_date="2026-12-16",
        )
        self.assertIsNotNone(st)
        self.assertEqual(st["kind"], "balance")
        self.assertAlmostEqual(st["balance"], 16406.90, places=2)

        # 3. Record pending payment -> immediately lowers debt balance
        debt = self.db.add_debt(
            {"name": "Chase Sapphire (5238)", "category": "Credit Card", "balance": 16406.90, "apr": 26.99, "min_payment": 410.0}
        )
        pay1, created1 = self.db.record_pending_debt_payment(
            debt_id=debt["id"],
            amount=2693.00,
            payment_date="2026-12-16",
            card_last4="5238",
            email_message_id="<chase-sched-1>",
            notes="Email: Your credit card payment is scheduled",
        )
        self.assertTrue(created1)
        self.assertEqual(pay1["status"], "pending")
        cur_debt = next(d for d in self.db.list_debts() if d["id"] == debt["id"])
        self.assertAlmostEqual(cur_debt["balance"], 13713.90, places=2)
        self.assertAlmostEqual(cur_debt["plaid_balance"], 16406.90, places=2)

        # 4. Duplicate confirmation email ("Payment posted") for same amount MUST NOT double-count
        _, created2 = self.db.record_pending_debt_payment(
            debt_id=debt["id"],
            amount=2693.00,
            payment_date="2026-12-17",
            card_last4="5238",
            email_message_id="<chase-posted-2>",
            notes="Email: Thank you for your payment",
        )
        self.assertFalse(created2)
        cur_debt = next(d for d in self.db.list_debts() if d["id"] == debt["id"])
        self.assertAlmostEqual(cur_debt["balance"], 13713.90, places=2)

        # 5. Plaid sync BEFORE settlement (stale balance $16,406.90) MUST preserve $13,713.90
        updated_pre = self.db.reconcile_plaid_debt_balance(debt["id"], 16406.90)
        self.assertAlmostEqual(updated_pre["balance"], 13713.90, places=2)
        self.assertEqual(len(self.db.list_debt_payments(status="pending", debt_id=debt["id"])), 1)

        # 6. Plaid sync AFTER settlement (balance dropped to $13,713.90 + negative tx) MUST settle with ZERO double-count
        updated_post = self.db.reconcile_plaid_debt_balance(debt["id"], 13713.90)
        self.assertAlmostEqual(updated_post["balance"], 13713.90, places=2)
        self.assertEqual(len(self.db.list_debt_payments(status="pending", debt_id=debt["id"])), 0)
        settled = self.db.list_debt_payments(status="settled", debt_id=debt["id"])
        self.assertEqual(len(settled), 1)
        self.assertAlmostEqual(settled[0]["amount"], 2693.00, places=2)


if __name__ == "__main__":
    unittest.main()
