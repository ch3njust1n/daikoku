"""Gemini API client for context-grounded financial coaching chat and daily summaries.
Includes a transparent local analytics fallback when no GEMINI_API_KEY is configured yet.
"""

from datetime import date
import json
import os
from typing import Any, Dict, List, Optional, Tuple
import urllib.error
import urllib.request


GEMINI_ENDPOINT_TMPL = (
    "https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent?key={api_key}"
)
GEMINI_MODELS_URL_TMPL = (
    "https://generativelanguage.googleapis.com/v1beta/models?key={api_key}&pageSize=100"
)
VALID_THINKING_LEVELS = {"AUTO", "MINIMAL", "LOW", "MEDIUM", "HIGH", "XHIGH"}


def list_available_gemini_models(api_key: str, timeout: float = 12.0) -> Tuple[List[Dict[str, str]], str]:
    """Fetch live generateContent-capable Gemini models for the user's API key."""
    key = (api_key or "").strip()
    if not key:
        return [], "Add your Gemini API key first."
    url = GEMINI_MODELS_URL_TMPL.format(api_key=key)
    req = urllib.request.Request(url, method="GET")
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            body = json.loads(resp.read().decode("utf-8"))
        models = []
        for m in body.get("models", []):
            methods = m.get("supportedGenerationMethods") or []
            if "generateContent" not in methods:
                continue
            name = (m.get("name") or "").replace("models/", "")
            if not name.startswith("gemini-4"):
                continue
            if any(skip in name for skip in ("embedding", "imagen", "veo", "tts")):
                continue
            models.append({"id": name, "label": m.get("displayName") or name})
        models.sort(key=lambda x: x["id"], reverse=True)
        return models, ""
    except Exception as exc:
        return [], f"Could not fetch live models: {exc}"


def build_financial_context_text(snapshot: Dict[str, Any]) -> str:
    """Serialize live user financial state into a compact, high-signal prompt block."""
    profile = snapshot.get("profile", {})
    paycheck = snapshot.get("paycheck", {})
    rent = snapshot.get("rent", {})
    debt_cmp = snapshot.get("debt_comparison", {})
    analytics = snapshot.get("analytics", {})
    debts = snapshot.get("debts", [])
    recent_tx = snapshot.get("recent_transactions", [])[:12]

    lines = [
        "=== USER LIVE FINANCIAL SNAPSHOT ===",
        f"Data Mode: {'DEMO SAMPLE DATA (user has not entered real numbers yet)' if profile.get('is_demo_data') else 'USER REAL NUMBERS'}",
        f"As of Date: {analytics.get('as_of', date.today().isoformat())} (Day {analytics.get('day_of_month')}/{analytics.get('days_in_month')})",
        "",
        "[PAYCHECK & TAXES (2026 Estimate)]",
        f"- Gross Annual: ${paycheck.get('gross_annual', 0):,.2f} ({paycheck.get('pay_frequency')}, {paycheck.get('state')}, {paycheck.get('filing_status')})",
        f"- Net Per Paycheck: ${paycheck.get('net_per_paycheck', 0):,.2f}",
        f"- Baseline Monthly Net (budget base): ${paycheck.get('monthly_net_budget_base', 0):,.2f} (True monthly avg: ${paycheck.get('monthly_net_avg', 0):,.2f})",
        f"- Effective Tax Rate: {paycheck.get('effective_tax_rate_pct', 0)}% | Take-home: {paycheck.get('take_home_pct', 0)}%",
        "",
        "[RENT AFFORDABILITY]",
        f"- Target Area: {profile.get('target_city') or 'Not set'}",
        f"- Debt-Crusher Rent: ${rent.get('tiers', {}).get('debt_crusher_rent', 0):,.0f}/mo | Balanced Safe: ${rent.get('tiers', {}).get('balanced_rent', 0):,.0f}/mo | Hard Ceiling: ${rent.get('tiers', {}).get('hard_ceiling_rent', 0):,.0f}/mo",
        f"- Candidate Rent Tested: ${rent.get('candidate', {}).get('rent', 0):,.0f}/mo (+${rent.get('utilities', 0):,.0f} utilities = {rent.get('candidate', {}).get('pct_of_net', 0)}% of net) -> Verdict: {rent.get('candidate', {}).get('verdict_label')}",
        "",
        "[DEBT PORTFOLIO]",
        f"- Total Debt: ${debt_cmp.get('total_debt', 0):,.2f} | Weighted APR: {debt_cmp.get('weighted_apr_pct', 0)}% | Monthly Interest Burn: ${debt_cmp.get('monthly_interest_burn', 0):,.2f}/mo",
        f"- Total Minimums: ${debt_cmp.get('total_minimums', 0):,.2f}/mo | Planned Extra Payment: ${debt_cmp.get('extra_monthly', 0):,.2f}/mo",
        f"- Avalanche Payoff: {debt_cmp.get('avalanche', {}).get('months', 0)} months ({debt_cmp.get('avalanche', {}).get('payoff_date')}), Total Interest: ${debt_cmp.get('avalanche', {}).get('total_interest', 0):,.2f}",
        f"- Snowball Payoff: {debt_cmp.get('snowball', {}).get('months', 0)} months ({debt_cmp.get('snowball', {}).get('payoff_date')}), Total Interest: ${debt_cmp.get('snowball', {}).get('total_interest', 0):,.2f}",
        f"- Minimums Only: {debt_cmp.get('minimums_only', {}).get('months', 0)} months, Total Interest: ${debt_cmp.get('minimums_only', {}).get('total_interest', 0):,.2f}",
    ]
    for d in debts[:10]:
        lines.append(
            f"  * {d['name']} ({d['category']}): ${float(d['balance']):,.2f} @ {float(d['apr']):.2f}% APR, min ${float(d['min_payment']):,.2f}/mo"
        )

    s = analytics.get("summary", {})
    reg = analytics.get("regression_model", {})
    lines += [
        "",
        "[SPENDING & REAL-TIME REGRESSION FORECAST]",
        f"- Today Spend: ${s.get('today_spend', 0):,.2f} | Last 7d: ${s.get('last_7d_spend', 0):,.2f} | MTD Total: ${s.get('mtd_total_spend', 0):,.2f}",
        f"- Daily Safe-to-Spend (Discretionary): ${s.get('daily_safe_to_spend', 0):,.2f}/day ({analytics.get('days_remaining')} days left)",
        f"- Projected End-of-Month Total: ${s.get('projected_eom_total', 0):,.2f} vs Budget ${s.get('total_monthly_budget', 0):,.2f} (Variance: ${s.get('projected_eom_variance', 0):+,.2f})",
        f"- Regression Equation (R^2={reg.get('r_squared', 0)}): {reg.get('equation', '')}",
    ]
    for insight in reg.get("behavioral_insights", []):
        lines.append(f"  * Insight: {insight}")

    lines.append("- Top Category Forecasts:")
    for cf in analytics.get("category_forecasts", [])[:6]:
        lines.append(
            f"  * {cf['category']}: MTD ${cf['actual_mtd']:,.2f} / Budget ${cf['budget_limit']:,.0f}, Projected EOM ${cf['projected_eom']:,.0f} ({cf['status']})"
        )

    opt = analytics.get("optimization", {})
    lines.append("- Top Cash-Flow Optimization Cuts:")
    for rec in opt.get("top_recommendations", [])[:4]:
        lines.append(
            f"  * Cut {rec['category']} by ${rec['suggested_monthly_cut']:,.0f}/mo ({rec['cut_pct']:.0f}%) -> saves {rec['debt_months_saved']} mos & ${rec['debt_interest_saved']:,.0f} interest"
        )

    if recent_tx:
        lines.append("- Most Recent Transactions:")
        for tx in recent_tx[:8]:
            lines.append(f"  * {tx['date']} | {tx['merchant']} ({tx['category']}): ${float(tx['amount']):,.2f}")

    return "\n".join(lines)


def _call_gemini_api(
    api_key: str,
    model: str,
    system_instruction: str,
    contents: List[Dict[str, Any]],
    temperature: float = 0.5,
    thinking_level: str = "AUTO",
    timeout: float = 30.0,
) -> Tuple[Optional[str], str]:
    """POST to Gemini REST generateContent endpoint. Returns (text, error)."""
    clean_model = (model or "gemini-3.8-flash").strip()
    url = GEMINI_ENDPOINT_TMPL.format(model=clean_model, api_key=api_key.strip())
    gen_config: Dict[str, Any] = {
        "temperature": temperature,
        "maxOutputTokens": 1200,
    }
    level = (thinking_level or "AUTO").upper().strip()
    # Gemini 3+ models use thinkingConfig.thinkingLevel (MINIMAL/LOW/MEDIUM/HIGH/XHIGH)
    if level in VALID_THINKING_LEVELS and level != "AUTO" and not clean_model.startswith("gemini-2."):
        gen_config["thinkingConfig"] = {"thinkingLevel": level}

    payload = {
        "system_instruction": {"parts": [{"text": system_instruction}]},
        "contents": contents,
        "generationConfig": gen_config,
    }
    data = json.dumps(payload).encode("utf-8")
    req = urllib.request.Request(
        url, data=data, headers={"Content-Type": "application/json"}, method="POST"
    )
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            body = json.loads(resp.read().decode("utf-8"))
            candidates = body.get("candidates") or []
            if not candidates:
                return None, "Gemini returned no candidates."
            parts = candidates[0].get("content", {}).get("parts", [])
            # Skip internal thought parts so only the final coaching answer is shown/spoken
            text = "".join(p.get("text", "") for p in parts if not p.get("thought")).strip()
            if not text:
                return None, "Gemini returned an empty response."
            return text, ""
    except urllib.error.HTTPError as exc:
        try:
            err_json = json.loads(exc.read().decode("utf-8"))
            msg = err_json.get("error", {}).get("message", f"HTTP {exc.code}")
        except Exception:
            msg = f"HTTP {exc.code}: {exc.reason}"
        return None, f"Gemini API error: {msg}"
    except urllib.error.URLError as exc:
        return None, f"Network error reaching Gemini API: {exc.reason}"
    except Exception as exc:
        return None, f"Unexpected error: {exc}"


def _local_fallback_chat(user_message: str, snapshot: Dict[str, Any], reason: str = "") -> str:
    """Grounded, math-accurate local response when Gemini API key isn't set or is offline."""
    msg = (user_message or "").lower()
    paycheck = snapshot.get("paycheck", {})
    rent = snapshot.get("rent", {})
    debt_cmp = snapshot.get("debt_comparison", {})
    analytics = snapshot.get("analytics", {})
    s = analytics.get("summary", {})
    recs = analytics.get("optimization", {}).get("top_recommendations", [])
    reg = analytics.get("regression_model", {})

    note = (
        f"*(Local Analytics Mode — {reason or 'add your Gemini API key in Android Alerts & Settings for full Gemini conversational coaching'})*\n\n"
    )

    if any(k in msg for k in ("rent", "apartment", "housing", "lease", "place")):
        t = rent.get("tiers", {})
        cand = rent.get("candidate", {})
        return note + (
            f"Based on your estimated baseline take-home of **${paycheck.get('monthly_net_budget_base', 0):,.0f}/mo** "
            f"and **${debt_cmp.get('total_minimums', 0):,.0f}/mo** in debt minimums:\n"
            f"- **Debt-Crusher Rent (Best for wiping debt fast):** up to **${t.get('debt_crusher_rent', 0):,.0f}/mo**\n"
            f"- **Balanced Safe Target:** up to **${t.get('balanced_rent', 0):,.0f}/mo**\n"
            f"- **Hard Ceiling (Do Not Exceed):** **${t.get('hard_ceiling_rent', 0):,.0f}/mo**\n\n"
            f"Your current candidate rent (**${cand.get('rent', 0):,.0f}/mo** + ${rent.get('utilities', 0):,.0f} utilities = {cand.get('pct_of_net', 0)}% of net) is rated **{cand.get('verdict_label')}**, leaving about **${cand.get('extra_for_debt', 0):,.0f}/mo** for extra debt payoff (debt-free by **{cand.get('debt_free_date')}**)."
        )

    if any(k in msg for k in ("paycheck", "tax", "take home", "take-home", "salary", "net")):
        bp = paycheck.get("breakdown_per_paycheck", {})
        return note + (
            f"At **${paycheck.get('gross_annual', 0):,.0f}/yr** ({paycheck.get('pay_frequency')}, {paycheck.get('state')}, {paycheck.get('filing_status')}):\n"
            f"- **Estimated Net Paycheck:** **${paycheck.get('net_per_paycheck', 0):,.2f}** (out of ${bp.get('gross', 0):,.2f} gross)\n"
            f"- Per-paycheck withholdings: Federal ${bp.get('federal_tax', 0):,.2f} | State/SDI ${(bp.get('state_tax', 0) + bp.get('state_sdi', 0)):,.2f} | FICA ${(bp.get('social_security', 0) + bp.get('medicare', 0)):,.2f} | Pre-tax ${(bp.get('pretax_401k', 0) + bp.get('pretax_benefits', 0)):,.2f}\n"
            f"- **Effective Tax Rate:** {paycheck.get('effective_tax_rate_pct', 0)}% | **Budget Base Monthly Net:** **${paycheck.get('monthly_net_budget_base', 0):,.2f}/mo**."
        )

    if any(k in msg for k in ("debt", "avalanche", "snowball", "apr", "loan", "card", "pay off", "payoff")):
        av = debt_cmp.get("avalanche", {})
        sn = debt_cmp.get("snowball", {})
        hl = debt_cmp.get("highlights", {})
        return note + (
            f"You currently have **${debt_cmp.get('total_debt', 0):,.2f}** in debt (weighted APR **{debt_cmp.get('weighted_apr_pct', 0)}%**, costing **${debt_cmp.get('monthly_interest_burn', 0):,.2f}/mo** in interest).\n"
            f"- **Debt Avalanche (highest APR first):** Debt-free in **{av.get('months', 0)} months ({av.get('payoff_date')})** with **${av.get('total_interest', 0):,.2f}** total interest.\n"
            f"- **Debt Snowball (smallest balance first):** Debt-free in **{sn.get('months', 0)} months ({sn.get('payoff_date')})** with **${sn.get('total_interest', 0):,.2f}** total interest.\n"
            f"- Putting **${debt_cmp.get('extra_monthly', 0):,.0f}/mo** extra toward Avalanche saves **${hl.get('interest_saved_vs_minimums', 0):,.2f}** and **{hl.get('months_saved_vs_minimums', 0)} months** vs. paying minimums only."
        )

    # Default: Spending, regression & cash-flow optimization overview
    top_cut_lines = "\n".join(
        f"- **{r['category']}:** Projected ${r['current_projected']:,.0f}/mo — cutting **${r['suggested_monthly_cut']:,.0f}/mo** saves **{r['debt_months_saved']} mos** & **${r['debt_interest_saved']:,.0f}** in debt interest."
        for r in recs[:3]
    ) or "- Log a few transactions so the regression engine can identify your top spending cuts."

    insights = "\n".join(f"- {ins}" for ins in reg.get("behavioral_insights", [])[:2])
    return note + (
        f"Here is your live spending & cash-flow check:\n"
        f"- **Daily Safe-to-Spend:** **${s.get('daily_safe_to_spend', 0):,.2f}/day** ({analytics.get('days_remaining', 1)} days left this month)\n"
        f"- **Projected End-of-Month Total:** **${s.get('projected_eom_total', 0):,.2f}** vs budget **${s.get('total_monthly_budget', 0):,.2f}**\n\n"
        f"**Top Cuts Ranked by Debt Impact:**\n{top_cut_lines}\n\n"
        f"**Regression Model Patterns (`R²={reg.get('r_squared', 0)}`):**\n{insights}"
    )


def chat_with_coach(
    user_message: str,
    history: List[Dict[str, Any]],
    snapshot: Dict[str, Any],
    settings: Dict[str, str],
) -> Tuple[str, str]:
    """Send a grounded coaching query to Gemini (or local fallback). Returns (reply, model_used)."""
    api_key = (settings.get("gemini_api_key") or os.environ.get("GEMINI_API_KEY") or "").strip()
    model = (settings.get("gemini_model") or "gemini-3.8-flash").strip()
    thinking_level = (settings.get("gemini_thinking_level") or "AUTO").strip().upper()

    if not api_key:
        return _local_fallback_chat(user_message, snapshot), "local-fallback"

    context_block = build_financial_context_text(snapshot)
    system_instruction = (
        "You are BudgetPilot, a sharp, empathetic, practical personal finance coach helping the user "
        "get out of debt, choose an affordable apartment rent, and curb daily overspending. "
        "Always ground your advice in the EXACT numbers in the Live Financial Snapshot below. "
        "Keep replies concise, clear, encouraging, and action-oriented (use short bullet points; "
        "write naturally so it also sounds great when read aloud via Text-to-Speech). "
        "Never invent numbers not present in the snapshot.\n\n"
        + context_block
    )

    contents: List[Dict[str, Any]] = []
    for m in history[-10:]:
        role = "user" if m.get("role") == "user" else "model"
        contents.append({"role": role, "parts": [{"text": str(m.get("content", ""))}]})
    contents.append({"role": "user", "parts": [{"text": user_message}]})

    reply, err = _call_gemini_api(
        api_key, model, system_instruction, contents, temperature=0.45, thinking_level=thinking_level
    )
    if reply:
        return reply, model
    return _local_fallback_chat(user_message, snapshot, reason=err), "local-fallback"


def generate_daily_summary(
    snapshot: Dict[str, Any], settings: Dict[str, str]
) -> Tuple[str, str]:
    """Generate today's concise daily financial briefing via Gemini (or local fallback)."""
    api_key = (settings.get("gemini_api_key") or os.environ.get("GEMINI_API_KEY") or "").strip()
    model = (settings.get("gemini_model") or "gemini-3.8-flash").strip()
    thinking_level = (settings.get("gemini_thinking_level") or "AUTO").strip().upper()
    s = snapshot.get("analytics", {}).get("summary", {})
    reg = snapshot.get("analytics", {}).get("regression_model", {})
    recs = snapshot.get("analytics", {}).get("optimization", {}).get("top_recommendations", [])
    debt_cmp = snapshot.get("debt_comparison", {})

    if api_key:
        context_block = build_financial_context_text(snapshot)
        system_instruction = (
            "You are BudgetPilot generating the user's crisp Daily Financial Briefing. "
            "Format into 3 short sections with clear numbers:\n"
            "1. Today's Pulse (today's spend vs Daily Safe-to-Spend)\n"
            "2. Regression Watch (biggest projected overspend category + weekend/payday pattern if relevant)\n"
            "3. Tomorrow's One Move (one specific dollar target & how it moves their debt-free date).\n"
            "Keep under 160 words, clear and motivating, suitable for a phone notification or read-aloud."
        )
        contents = [
            {
                "role": "user",
                "parts": [{"text": "Generate today's daily financial summary from my live data:\n\n" + context_block}],
            }
        ]
        reply, err = _call_gemini_api(
            api_key, model, system_instruction, contents, temperature=0.4, thinking_level=thinking_level
        )
        if reply:
            return reply, model
        fallback_note = f"(Local Summary — {err})\n"
    else:
        fallback_note = "(Local Daily Briefing — add Gemini API key in Settings for AI-written digests)\n"

    top_cat = recs[0] if recs else None
    watch_line = (
        f"**{top_cat['category']}** is projected at **${top_cat['current_projected']:,.0f}/mo** "
        f"({top_cat['reason']}). Trimming **${top_cat['suggested_monthly_cut']:,.0f}/mo** shaves "
        f"**{top_cat['debt_months_saved']} months** and **${top_cat['debt_interest_saved']:,.0f}** off your debt."
        if top_cat
        else "Spending pace looks clean across tracked categories so far."
    )
    insight_line = reg.get("behavioral_insights", [""])[0]
    summary_text = (
        f"{fallback_note}"
        f"**1. Today's Pulse:** Spent **${s.get('today_spend', 0):,.2f}** today. "
        f"Your discretionary **Daily Safe-to-Spend** is **${s.get('daily_safe_to_spend', 0):,.2f}/day** "
        f"for the remaining {snapshot.get('analytics', {}).get('days_remaining', 1)} days this month.\n"
        f"**2. Regression Watch:** {watch_line} {insight_line}\n"
        f"**3. Debt Momentum:** Total debt **${debt_cmp.get('total_debt', 0):,.2f}** — "
        f"Avalanche target debt-free date is **{debt_cmp.get('avalanche', {}).get('payoff_date', 'N/A')}** "
        f"(keep tomorrow's discretionary spend under **${s.get('daily_safe_to_spend', 0):,.2f}**)."
    )
    return summary_text, "local-fallback"
