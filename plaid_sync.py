"""Server-side Plaid REST API client for long-term data collection & storage in finance.db.

All synced balances, credit/loan liabilities, and transactions are stored in SQLite,
automatically firing SQLite CDC triggers (cdc_events) which stream live to Android via SSE.
"""

from datetime import date
import json
from typing import Any, Dict, Tuple
import urllib.error
import urllib.request

from db import FinanceDB, infer_category


def _base_url(env: str) -> str:
    return "https://sandbox.plaid.com" if (env or "").lower().strip() == "sandbox" else "https://production.plaid.com"


def _post_plaid(env: str, endpoint: str, body: Dict[str, Any], timeout: float = 25.0) -> Tuple[Any, str]:
    url = _base_url(env) + endpoint
    raw = json.dumps(body).encode("utf-8")
    req = urllib.request.Request(
        url,
        data=raw,
        headers={
            "Content-Type": "application/json",
            "PLAID-VERSION": "2020-09-14",
        },
        method="POST",
    )
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return json.loads(resp.read().decode("utf-8")), ""
    except urllib.error.HTTPError as exc:
        try:
            err = json.loads(exc.read().decode("utf-8"))
            msg = err.get("display_message") or err.get("error_message") or f"Plaid HTTP {exc.code}"
        except Exception:
            msg = f"Plaid HTTP {exc.code}: {exc.reason}"
        return None, msg
    except Exception as exc:
        return None, f"Plaid network error: {exc}"


def create_hosted_link(
    client_id: str, secret: str, env: str, item_type: str = "bank"
) -> Tuple[Dict[str, str], str]:
    if not client_id.strip() or not secret.strip():
        return {}, "Enter your Plaid Client ID and Secret first."
    clean_type = (item_type or "bank").strip().lower()
    if clean_type == "brokerage":
        products = ["investments"]
        optional_products = []
    elif clean_type == "student_loans":
        products = ["liabilities"]
        optional_products = ["transactions"]
    else:
        products = ["transactions"]
        optional_products = ["liabilities"]

    body: Dict[str, Any] = {
        "client_id": client_id.strip(),
        "secret": secret.strip(),
        "client_name": "BudgetPilot",
        "language": "en",
        "country_codes": ["US"],
        "user": {"client_user_id": "budgetpilot-owner"},
        "products": products,
        "hosted_link": {},
    }
    if optional_products:
        body["optional_products"] = optional_products

    resp, err = _post_plaid(env, "/link/token/create", body)
    if not resp:
        return {}, err
    link_token = resp.get("link_token", "")
    hosted_url = resp.get("hosted_link_url", "")
    if not link_token or not hosted_url:
        return {}, "Plaid did not return hosted_link_url. Enable Hosted Link in Plaid Dashboard."
    return {"link_token": link_token, "hosted_link_url": hosted_url}, ""


def complete_hosted_link(client_id: str, secret: str, env: str, link_token: str) -> Tuple[Dict[str, str], str]:
    if not link_token.strip():
        return {}, "Create a Plaid Link session first."
    resp, err = _post_plaid(
        env,
        "/link/token/get",
        {"client_id": client_id.strip(), "secret": secret.strip(), "link_token": link_token.strip()},
    )
    if not resp:
        return {}, err

    public_token = ""
    inst_name = "Connected Bank"
    for sess in reversed(resp.get("link_sessions") or []):
        adds = (sess.get("results") or {}).get("item_add_results") or []
        if adds:
            public_token = adds[0].get("public_token", "")
            inst_name = (adds[0].get("institution") or {}).get("name") or inst_name
            if public_token:
                break
    if not public_token:
        return {}, "Bank link not completed yet. Finish in browser, then click Complete & Sync."

    ex, ex_err = _post_plaid(
        env,
        "/item/public_token/exchange",
        {"client_id": client_id.strip(), "secret": secret.strip(), "public_token": public_token},
    )
    if not ex or not ex.get("access_token"):
        return {}, ex_err or "Failed to exchange Plaid public_token."
    return {"access_token": ex["access_token"], "institution_name": inst_name}, ""


def connect_sandbox_instant(client_id: str, secret: str) -> Tuple[Dict[str, str], str]:
    if not client_id.strip() or not secret.strip():
        return {}, "Enter your Plaid Client ID and Sandbox Secret first."
    resp, err = _post_plaid(
        "sandbox",
        "/sandbox/public_token/create",
        {
            "client_id": client_id.strip(),
            "secret": secret.strip(),
            "institution_id": "ins_109508",
            "initial_products": ["transactions", "liabilities"],
        },
    )
    if not resp or not resp.get("public_token"):
        return {}, err or "Sandbox public_token creation failed."
    ex, ex_err = _post_plaid(
        "sandbox",
        "/item/public_token/exchange",
        {"client_id": client_id.strip(), "secret": secret.strip(), "public_token": resp["public_token"]},
    )
    if not ex or not ex.get("access_token"):
        return {}, ex_err or "Sandbox token exchange failed."
    return {"access_token": ex["access_token"], "institution_name": "Plaid Sandbox Bank"}, ""


def _map_category(primary: str, merchant: str) -> str:
    p = (primary or "").upper()
    if p == "FOOD_AND_DRINK":
        inf = infer_category(merchant)
        return inf if inf in ("Groceries", "Delivery & Coffee", "Dining Out") else "Dining Out"
    mapping = {
        "GENERAL_MERCHANDISE": "Shopping",
        "TRANSPORTATION": "Transportation",
        "TRAVEL": "Travel & Rideshare",
        "ENTERTAINMENT": "Entertainment",
        "MEDICAL": "Healthcare",
        "PERSONAL_CARE": "Personal Care",
    }
    if p in mapping:
        return mapping[p]
    if p == "RENT_AND_UTILITIES":
        return "Housing & Rent" if "rent" in merchant.lower() else "Utilities"
    return infer_category(merchant)


def _sync_single_item(
    db: FinanceDB,
    client_id: str,
    secret: str,
    env: str,
    item: Dict[str, Any],
) -> Dict[str, Any]:
    access_token = (item.get("access_token") or "").strip()
    item_type = (item.get("item_type") or "bank").strip().lower()
    inst_name = (item.get("institution_name") or "Institution").strip()
    auth = {"client_id": client_id, "secret": secret, "access_token": access_token}

    accounts_synced = 0
    investments_synced = 0
    added_count = 0
    errors = []

    # A. Brokerage / Investments item
    if item_type == "brokerage":
        inv_resp, inv_err = _post_plaid(env, "/investments/holdings/get", auth)
        if inv_resp:
            holdings = inv_resp.get("holdings") or []
            cost_by_acct: Dict[str, float] = {}
            count_by_acct: Dict[str, int] = {}
            for h in holdings:
                aid = h.get("account_id", "")
                cb = float(h.get("cost_basis") or 0.0)
                cost_by_acct[aid] = cost_by_acct.get(aid, 0.0) + cb
                count_by_acct[aid] = count_by_acct.get(aid, 0) + 1
            for acct in inv_resp.get("accounts") or []:
                aid = acct.get("account_id", "")
                mask = acct.get("mask") or ""
                raw_name = acct.get("name") or "Brokerage"
                display_name = f"{raw_name} {mask}".strip() if (mask and mask not in raw_name) else raw_name
                bal = float((acct.get("balances") or {}).get("current") or 0.0)
                subtype = (acct.get("subtype") or acct.get("type") or "brokerage").lower()
                db.upsert_investment(
                    account_name=display_name,
                    institution_name=inst_name,
                    account_type=subtype,
                    balance=bal,
                    cost_basis=round(cost_by_acct.get(aid, 0.0), 2),
                    holdings_count=count_by_acct.get(aid, 0),
                )
                investments_synced += 1
        else:
            bal_resp, bal_err = _post_plaid(env, "/accounts/balance/get", auth)
            if bal_resp:
                for acct in bal_resp.get("accounts") or []:
                    mask = acct.get("mask") or ""
                    raw_name = acct.get("name") or "Brokerage"
                    display_name = f"{raw_name} {mask}".strip() if (mask and mask not in raw_name) else raw_name
                    bal = float((acct.get("balances") or {}).get("current") or 0.0)
                    subtype = (acct.get("subtype") or acct.get("type") or "brokerage").lower()
                    db.upsert_investment(display_name, inst_name, subtype, bal, 0.0, 0)
                    investments_synced += 1
            else:
                errors.append(f"{inst_name}: {inv_err or bal_err}")
        db.update_plaid_item_sync(int(item["id"]), item.get("cursor") or "")
        return {
            "accounts_synced": accounts_synced,
            "investments_synced": investments_synced,
            "transactions_added": 0,
            "error": "; ".join(errors),
        }

    # B. Bank / Credit Cards / Student Loans: Liabilities + Balances
    apr_map: Dict[str, float] = {}
    min_map: Dict[str, float] = {}
    student_ids = set()
    liab_resp, _ = _post_plaid(env, "/liabilities/get", auth)
    if liab_resp:
        liab = liab_resp.get("liabilities") or {}
        for c in liab.get("credit") or []:
            aid = c.get("account_id", "")
            if c.get("minimum_payment_amount"):
                min_map[aid] = float(c["minimum_payment_amount"])
            for idx, a in enumerate(c.get("aprs") or []):
                if a.get("apr_type") == "purchase_apr" or idx == 0:
                    if a.get("apr_percentage"):
                        apr_map[aid] = float(a["apr_percentage"])
        for l in liab.get("student") or []:
            aid = l.get("account_id", "")
            student_ids.add(aid)
            if l.get("interest_rate_percentage"):
                apr_map[aid] = float(l["interest_rate_percentage"])
            if l.get("minimum_payment_amount"):
                min_map[aid] = float(l["minimum_payment_amount"])

    debt_id_by_acct: Dict[str, int] = {}
    bal_resp, bal_err = _post_plaid(env, "/accounts/balance/get", auth)
    if bal_resp:
        existing_debts = db.list_debts()
        for acct in bal_resp.get("accounts") or []:
            atype = (acct.get("type") or "").lower()
            subtype = (acct.get("subtype") or "").lower()
            aid = acct.get("account_id", "")
            mask = acct.get("mask") or ""
            raw_name = acct.get("name") or "Account"
            display_name = f"{raw_name} {mask}".strip() if (mask and mask not in raw_name) else raw_name
            bal = float((acct.get("balances") or {}).get("current") or 0.0)

            if atype == "investment":
                db.upsert_investment(display_name, inst_name, subtype or "brokerage", bal, 0.0, 0)
                investments_synced += 1
                continue

            if atype not in ("credit", "loan"):
                continue

            is_student = (
                aid in student_ids
                or "student" in subtype
                or "student" in raw_name.lower()
                or item_type == "student_loans"
            )
            cat = "Student Loan" if is_student else ("Credit Card" if atype == "credit" else "Loan")
            apr = apr_map.get(aid, 6.0 if is_student else (22.99 if atype == "credit" else 7.5))
            min_pay = min_map.get(aid, max(25.0, round(bal * (0.011 if is_student else 0.025), 0)))

            match = next(
                (d for d in existing_debts if d["name"].lower() == display_name.lower() or (mask and mask in d["name"])),
                None,
            )
            if match:
                updated_d = db.reconcile_plaid_debt_balance(
                    int(match["id"]),
                    bal,
                    category=cat,
                    apr=apr,
                    min_payment=min_pay,
                )
                if aid and updated_d:
                    debt_id_by_acct[aid] = int(updated_d["id"])
            elif bal > 0.01:
                created_d = db.add_debt(
                    {
                        "name": display_name,
                        "category": cat,
                        "balance": bal,
                        "apr": apr,
                        "min_payment": min_pay,
                    }
                )
                if aid and created_d:
                    debt_id_by_acct[aid] = int(created_d["id"])
            accounts_synced += 1
    elif bal_err:
        errors.append(f"{inst_name}: {bal_err}")

    # C. Incremental Transactions for Bank/Card items
    cursor = (item.get("cursor") or "").strip()
    if item_type == "bank":
        has_more = True
        pages = 0
        while has_more and pages < 10:
            pages += 1
            req_body = dict(auth, count=100)
            if cursor:
                req_body["cursor"] = cursor
            tx_resp, tx_err = _post_plaid(env, "/transactions/sync", req_body)
            if not tx_resp:
                errors.append(f"{inst_name} tx: {tx_err}")
                break

            for tx in tx_resp.get("added") or []:
                tx_id = tx.get("transaction_id") or ""
                dedup = f"plaid:{tx_id}"
                if tx_id and db.is_email_processed(dedup):
                    continue
                amt = float(tx.get("amount") or 0.0)
                merchant = (tx.get("merchant_name") or tx.get("name") or "Purchase")[:80]
                pfc = (tx.get("personal_finance_category") or {}).get("primary") or ""
                tx_date = (tx.get("date") or date.today().isoformat())[:10]

                # Negative amount on a credit/loan account = payment credit -> settle matching pending email payment!
                if amt < -0.01:
                    tx_aid = tx.get("account_id") or ""
                    low_m = merchant.lower()
                    is_payment_credit = (
                        pfc.upper() in ("LOAN_PAYMENTS", "TRANSFER_IN")
                        or any(k in low_m for k in ("payment", "autopay", "thank you"))
                    )
                    if is_payment_credit and tx_aid in debt_id_by_acct and not bool(tx.get("pending")):
                        db.reconcile_plaid_payment_tx(
                            debt_id=debt_id_by_acct[tx_aid],
                            amount=abs(amt),
                            payment_date=tx_date,
                            plaid_tx_id=tx_id,
                            merchant=merchant,
                        )
                        if tx_id:
                            db.mark_email_processed(
                                dedup,
                                merchant,
                                "plaid",
                                "debt_payment_settled",
                                f"Settled payment ${abs(amt):.2f}",
                            )
                    continue

                if amt <= 0.01:
                    continue
                cat = _map_category(pfc, merchant)
                _, reconciled = db.reconcile_or_add_plaid_transaction(
                    {
                        "date": tx_date,
                        "merchant": merchant,
                        "category": cat,
                        "amount": round(abs(amt), 2),
                        "tx_type": "expense",
                        "source": "plaid",
                        "notes": pfc or f"Plaid ({inst_name})",
                    }
                )
                if tx_id:
                    db.mark_email_processed(
                        dedup,
                        merchant,
                        "plaid",
                        "reconciled" if reconciled else "transaction",
                        f"${amt:.2f} {cat}",
                    )
                added_count += 1

            cursor = tx_resp.get("next_cursor") or cursor
            has_more = bool(tx_resp.get("has_more"))

    db.update_plaid_item_sync(int(item["id"]), cursor)
    if item_type == "bank":
        db.update_settings({"plaid_cursor": cursor})

    return {
        "accounts_synced": accounts_synced,
        "investments_synced": investments_synced,
        "transactions_added": added_count,
        "error": "; ".join(errors),
    }


def sync_plaid_to_server_db(db: FinanceDB) -> Dict[str, Any]:
    """Pull live balances, liabilities, investments, and incremental transactions for ALL Plaid items."""
    s = db.get_settings()
    client_id = (s.get("plaid_client_id") or "").strip()
    secret = (s.get("plaid_secret") or "").strip()
    env = (s.get("plaid_env") or "production").strip()
    items = db.list_plaid_items()
    if not client_id or not secret or not items:
        return {"ok": False, "error": "Connect Plaid first.", "accounts_synced": 0, "investments_synced": 0, "transactions_added": 0}

    total_accts = 0
    total_inv = 0
    total_tx = 0
    errs = []
    for item in items:
        res = _sync_single_item(db, client_id, secret, env, item)
        total_accts += res["accounts_synced"]
        total_inv += res["investments_synced"]
        total_tx += res["transactions_added"]
        if res["error"]:
            errs.append(res["error"])

    return {
        "ok": len(errs) < len(items),
        "accounts_synced": total_accts,
        "investments_synced": total_inv,
        "transactions_added": total_tx,
        "added": total_tx,
        "latest_cdc_seq": db.latest_cdc_seq(),
        "error": "; ".join(errs),
        "message": f"Synced {len(items)} institution(s): {total_accts} debt, {total_inv} investment, +{total_tx} tx.",
    }
