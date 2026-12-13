"""Weekly Spending & Behavioral Deviation Report Engine.

Analyzes the last 7 days of spending against the prior 4-week rolling baseline,
detects emerging unhealthy habits / category surges / repeat-merchant streaks,
quantifies exact debt-payoff forecast drift via run_financial_forecast(), and
synthesizes a concise AI coaching report with deterministic local fallback.
"""

from collections import defaultdict
from datetime import date, datetime, timedelta
import json
import math
import re
from typing import Any, Dict, List, Optional, Tuple
import urllib.error
import urllib.request

from forecast_engine import run_financial_forecast
from gemini_client import GEMINI_ENDPOINT_TMPL


def _parse_iso_date(raw: str) -> Optional[date]:
    try:
        return date.fromisoformat(str(raw or "")[:10])
    except ValueError:
        return None


def compute_weekly_spending_analysis(
    snapshot: Dict[str, Any],
    end_date: Optional[date] = None,
) -> Dict[str, Any]:
    """Deterministically analyze the last 7 days vs prior 4-week rolling baseline + forecast drift."""
    today = end_date or date.today()
    week_start = today - timedelta(days=6)
    base_end = week_start - timedelta(days=1)
    base_start = base_end - timedelta(days=27)  # 4 full prior weeks (28 days)

    transactions = snapshot.get("recent_transactions") or []
    budgets = snapshot.get("budgets") or []
    profile = snapshot.get("profile") or {}
    payoff_plan = snapshot.get("payoff_plan") or {}

    budget_map = {str(b.get("category") or "Other"): float(b.get("monthly_limit") or 0.0) for b in budgets}
    budget_kind = {str(b.get("category") or "Other"): str(b.get("kind") or "discretionary") for b in budgets}

    # Filter expense transactions into current 7-day window and 4 prior 7-day baseline buckets
    week_txs: List[Dict[str, Any]] = []
    base_weeks_total = [0.0, 0.0, 0.0, 0.0]
    base_cat_weeks: Dict[str, List[float]] = defaultdict(lambda: [0.0, 0.0, 0.0, 0.0])
    base_cat_counts: Dict[str, int] = defaultdict(int)
    base_merchant_counts: Dict[str, int] = defaultdict(int)
    base_merchant_totals: Dict[str, float] = defaultdict(float)

    for tx in transactions:
        if str(tx.get("tx_type") or "expense").lower() != "expense":
            continue
        amt = float(tx.get("amount") or 0.0)
        if amt <= 0:
            continue
        d = _parse_iso_date(tx.get("date"))
        if not d:
            continue
        cat = str(tx.get("category") or "Other").strip() or "Other"
        merch_key = re.sub(r"\s+", " ", str(tx.get("merchant") or "Unknown").strip().lower())

        if week_start <= d <= today:
            week_txs.append(tx)
        elif base_start <= d <= base_end:
            bucket = min(3, max(0, (d - base_start).days // 7))
            base_weeks_total[bucket] += amt
            base_cat_weeks[cat][bucket] += amt
            base_cat_counts[cat] += 1
            base_merchant_counts[merch_key] += 1
            base_merchant_totals[merch_key] += amt

    # Aggregate this week
    week_cat_totals: Dict[str, float] = defaultdict(float)
    week_cat_counts: Dict[str, int] = defaultdict(int)
    week_merch_totals: Dict[str, float] = defaultdict(float)
    week_merch_counts: Dict[str, int] = defaultdict(int)
    week_merch_display: Dict[str, str] = {}
    week_merch_cat: Dict[str, str] = {}
    week_day_totals: Dict[str, float] = defaultdict(float)

    total_this_week = 0.0
    discretionary_this_week = 0.0

    for tx in week_txs:
        amt = float(tx.get("amount") or 0.0)
        cat = str(tx.get("category") or "Other").strip() or "Other"
        merch_raw = str(tx.get("merchant") or "Unknown").strip()
        merch_key = re.sub(r"\s+", " ", merch_raw.lower())
        d_str = str(tx.get("date") or "")[:10]

        total_this_week += amt
        if budget_kind.get(cat, "discretionary") != "essential":
            discretionary_this_week += amt
        week_cat_totals[cat] += amt
        week_cat_counts[cat] += 1
        week_merch_totals[merch_key] += amt
        week_merch_counts[merch_key] += 1
        week_merch_display.setdefault(merch_key, merch_raw)
        week_merch_cat.setdefault(merch_key, cat)
        week_day_totals[d_str] += amt

    active_base_weeks = sum(1 for w in base_weeks_total if w > 0.0)
    base_weekly_avg = (sum(base_weeks_total) / 4.0) if active_base_weeks > 0 else 0.0
    base_weekly_var = (
        sum((w - base_weekly_avg) ** 2 for w in base_weeks_total) / 4.0
        if active_base_weeks > 1
        else 0.0
    )
    base_weekly_std = math.sqrt(base_weekly_var)

    # Also compute prorated weekly budget target (excluding rent if rent wasn't charged this week)
    weekly_non_rent_budget = sum(
        lim / 4.33 for cat, lim in budget_map.items() if cat != "Housing & Rent" and lim > 0
    )
    has_rent_this_week = week_cat_totals.get("Housing & Rent", 0.0) > 0
    weekly_target = weekly_non_rent_budget + (
        (budget_map.get("Housing & Rent", 0.0) / 4.33) if has_rent_this_week else 0.0
    )

    # Category breakdown & z-score / surge anomalies
    all_cats = sorted(
        set(week_cat_totals.keys()) | set(base_cat_weeks.keys()),
        key=lambda c: week_cat_totals.get(c, 0.0),
        reverse=True,
    )
    categories_out: List[Dict[str, Any]] = []
    anomalies: List[Dict[str, Any]] = []

    for cat in all_cats:
        wk_amt = round(week_cat_totals.get(cat, 0.0), 2)
        if wk_amt <= 0 and sum(base_cat_weeks.get(cat, [0.0])) <= 0:
            continue
        b_arr = base_cat_weeks.get(cat, [0.0, 0.0, 0.0, 0.0])
        b_avg = sum(b_arr) / 4.0
        b_std = math.sqrt(sum((x - b_avg) ** 2 for x in b_arr) / 4.0)
        wk_cap = round(budget_map.get(cat, 0.0) / 4.33, 2) if budget_map.get(cat, 0.0) > 0 else 0.0
        pct_change = round(((wk_amt - b_avg) / b_avg) * 100.0, 1) if b_avg >= 5.0 else (100.0 if wk_amt >= 25.0 else 0.0)
        z_score = round((wk_amt - b_avg) / max(b_std, 15.0), 2) if wk_amt > 0 else 0.0
        wk_cnt = week_cat_counts.get(cat, 0)
        b_cnt_avg = base_cat_counts.get(cat, 0) / 4.0

        cat_status = "normal"
        # Skip Housing & Rent lump-sum rent day from being called an "unhealthy habit"
        if cat != "Housing & Rent" and wk_amt >= 25.0:
            over_cap = wk_cap > 0 and wk_amt > wk_cap * 1.35 and (wk_amt - wk_cap) >= 20.0
            surged = (b_avg >= 10.0 and pct_change >= 40.0 and (wk_amt - b_avg) >= 25.0) or z_score >= 1.75
            if over_cap or surged:
                cat_status = "abnormal" if (z_score >= 2.2 or (wk_amt - max(b_avg, wk_cap)) >= 60.0) else "elevated"
                excess = max(wk_amt - b_avg, (wk_amt - wk_cap) if wk_cap > 0 else 0.0)
                verb = "spiked to" if pct_change >= 15.0 else "exceeded cap at"
                anomalies.append(
                    {
                        "type": "category_surge",
                        "severity": "high" if cat_status == "abnormal" else "medium",
                        "category": cat,
                        "title": f"{cat} {verb} ${wk_amt:,.0f} this week",
                        "detail": (
                            f"{pct_change:+.0f}% vs your ${b_avg:,.0f}/wk baseline"
                            + (f" (weekly cap ~${wk_cap:,.0f})" if wk_cap > 0 else "")
                            + f" across {wk_cnt} transaction{'s' if wk_cnt != 1 else ''}."
                        ),
                        "monthly_impact": round(max(0.0, excess) * 4.33, 2),
                    }
                )
            elif wk_cnt >= 3 and wk_cnt >= max(3, b_cnt_avg * 2.0):
                cat_status = "elevated"
                anomalies.append(
                    {
                        "type": "frequency_creep",
                        "severity": "watch",
                        "category": cat,
                        "title": f"Frequent {cat} purchases ({wk_cnt}x this week)",
                        "detail": f"Averaged {b_cnt_avg:.1f}x/wk previously; frequent small swipes (${wk_amt:,.0f} total) often signal a creeping habit.",
                        "monthly_impact": round(max(0.0, wk_amt - b_avg) * 4.33, 2),
                    }
                )

        if wk_amt > 0:
            categories_out.append(
                {
                    "category": cat,
                    "this_week": wk_amt,
                    "baseline_weekly_avg": round(b_avg, 2),
                    "weekly_budget_cap": wk_cap,
                    "pct_change": pct_change,
                    "z_score": z_score,
                    "tx_count": wk_cnt,
                    "status": cat_status,
                }
            )

    # Detect emerging new repeat-merchant habits (>=2 visits this week, rare in prior 4 weeks)
    for mkey, cnt in sorted(week_merch_counts.items(), key=lambda kv: week_merch_totals[kv[0]], reverse=True):
        m_total = week_merch_totals[mkey]
        b_cnt = base_merchant_counts.get(mkey, 0)
        if cnt >= 2 and b_cnt <= 1 and m_total >= 20.0:
            anomalies.append(
                {
                    "type": "new_habit",
                    "severity": "medium" if m_total >= 50.0 else "watch",
                    "category": week_merch_cat.get(mkey, "Other"),
                    "title": f"Emerging repeat habit: {week_merch_display[mkey]} ({cnt}x)",
                    "detail": f"Spent ${m_total:,.2f} across {cnt} visits this week (only {b_cnt}x in the prior 4 weeks).",
                    "monthly_impact": round(m_total * 4.33, 2),
                }
            )

    # Detect single-day splurge spike
    if week_day_totals and total_this_week >= 120.0:
        peak_day, peak_amt = max(week_day_totals.items(), key=lambda kv: kv[1])
        non_rent_peak = sum(
            float(t.get("amount") or 0.0)
            for t in week_txs
            if str(t.get("date") or "")[:10] == peak_day and str(t.get("category") or "") != "Housing & Rent"
        )
        if non_rent_peak >= 120.0 and non_rent_peak / max(total_this_week, 1.0) >= 0.48:
            day_name = _parse_iso_date(peak_day).strftime("%A") if _parse_iso_date(peak_day) else peak_day
            anomalies.append(
                {
                    "type": "single_day_spike",
                    "severity": "watch",
                    "category": "Discretionary",
                    "title": f"{day_name} spending spike (${non_rent_peak:,.0f})",
                    "detail": f"{day_name} ({peak_day}) accounted for {non_rent_peak / max(total_this_week, 1.0) * 100:.0f}% of your entire week's spending.",
                    "monthly_impact": round(max(0.0, non_rent_peak - (base_weekly_avg / 7.0)) * 2.0, 2),
                }
            )

    # Sort anomalies by severity then monthly impact
    sev_rank = {"high": 0, "medium": 1, "watch": 2}
    anomalies.sort(key=lambda a: (sev_rank.get(a.get("severity", "watch"), 3), -float(a.get("monthly_impact", 0.0))))
    anomalies = anomalies[:6]

    top_merchants = [
        {
            "merchant": week_merch_display[k],
            "category": week_merch_cat.get(k, "Other"),
            "total": round(week_merch_totals[k], 2),
            "count": week_merch_counts[k],
        }
        for k in sorted(week_merch_totals.keys(), key=lambda mk: week_merch_totals[mk], reverse=True)[:6]
    ]

    # Forecast drift modeling: how much does this week's abnormal overrun pull debt payoff off course?
    non_rent_this_week = round(total_this_week - week_cat_totals.get("Housing & Rent", 0.0), 2)
    non_rent_base_avg = round(
        sum(
            sum(v) / 4.0 for c, v in base_cat_weeks.items() if c != "Housing & Rent"
        ),
        2,
    )
    ref_weekly = weekly_non_rent_budget if weekly_non_rent_budget > 0 else non_rent_base_avg
    weekly_excess = max(0.0, non_rent_this_week - ref_weekly)
    # Never double-count overlapping category & merchant anomalies: compute net weekly excess * 4.33
    monthly_drift = round(weekly_excess * 4.33, 2)

    base_extra = float(payoff_plan.get("extra_monthly") or profile.get("extra_debt_payment") or 0.0)
    strategy = str(payoff_plan.get("strategy") or profile.get("debt_strategy") or "avalanche")

    fc_base = run_financial_forecast(
        snapshot,
        years=6,
        extra_monthly_override=base_extra,
        strategy=strategy,
        use_budget_model=False,
        trials=120,
    )
    base_df = fc_base["milestones"]["debt_free"]
    base_interest = float(fc_base.get("total_interest_paid") or sum(a.get("interest_paid", 0.0) for a in fc_base.get("account_payoffs", [])))

    if monthly_drift >= 25.0 and base_extra > 0:
        fc_drifted = run_financial_forecast(
            snapshot,
            years=6,
            extra_monthly_override=max(0.0, base_extra - monthly_drift),
            strategy=strategy,
            use_budget_model=False,
            trials=120,
        )
        drift_df = fc_drifted["milestones"]["debt_free"]
        drift_interest = float(fc_drifted.get("total_interest_paid") or sum(a.get("interest_paid", 0.0) for a in fc_drifted.get("account_payoffs", [])))
        delay_months = max(0, int(drift_df.get("months") or 0) - int(base_df.get("months") or 0))
        extra_interest = round(max(0.0, drift_interest - base_interest), 2)
        drifted_date = str(drift_df.get("date") or base_df.get("date") or "")
    else:
        delay_months = 0
        extra_interest = 0.0
        drifted_date = str(base_df.get("date") or "")

    high_flags = sum(1 for a in anomalies if a.get("severity") == "high")
    if delay_months >= 2 or high_flags >= 2 or monthly_drift >= 250.0:
        overall_status = "off_track"
    elif delay_months >= 1 or len(anomalies) >= 1 or monthly_drift >= 75.0:
        overall_status = "watch"
    else:
        overall_status = "on_track"

    return {
        "week_start": week_start.isoformat(),
        "week_end": today.isoformat(),
        "total_spent": round(total_this_week, 2),
        "non_rent_spent": non_rent_this_week,
        "discretionary_spent": round(discretionary_this_week, 2),
        "baseline_weekly_avg": round(base_weekly_avg, 2),
        "baseline_weekly_std": round(base_weekly_std, 2),
        "weekly_target": round(weekly_target, 2),
        "tx_count": len(week_txs),
        "status": overall_status,
        "monthly_drift_dollars": monthly_drift,
        "baseline_debt_free_date": str(base_df.get("date") or ""),
        "drifted_debt_free_date": drifted_date,
        "debt_free_delay_months": delay_months,
        "extra_interest_cost": extra_interest,
        "categories": categories_out,
        "top_merchants": top_merchants,
        "anomalies": anomalies,
    }


def _local_weekly_narrative(analysis: Dict[str, Any]) -> str:
    total = analysis["total_spent"]
    base = analysis["baseline_weekly_avg"]
    drift = analysis["monthly_drift_dollars"]
    delay = analysis["debt_free_delay_months"]
    extra_int = analysis["extra_interest_cost"]
    cats = analysis.get("categories") or []
    anomalies = analysis.get("anomalies") or []

    top_str = ", ".join(f"**{c['category']}** (${c['this_week']:,.0f})" for c in cats[:3]) or "no recorded expenses"
    lines = [
        f"**Weekly Pulse ({analysis['week_start']} to {analysis['week_end']}):** You spent **${total:,.2f}** across {analysis['tx_count']} transactions (4-week avg: ${base:,.2f}/wk). Top categories: {top_str}.",
    ]
    if anomalies:
        lines.append("**Abnormal Deviations & Emerging Habits:**")
        for a in anomalies[:3]:
            lines.append(f"- **{a['title']}** — {a['detail']}")
    else:
        lines.append("**Habit Check:** No abnormal spending surges or creeping repeat habits detected this week.")

    if delay > 0 or drift >= 50.0:
        lines.append(
            f"**Forecast Impact:** If this week's ~**${drift:,.0f}/mo** excess becomes a habit, it pushes your debt-free date from **{analysis['baseline_debt_free_date']}** to **{analysis['drifted_debt_free_date']}** (+{delay} mo, +**${extra_int:,.0f}** extra interest)."
        )
    else:
        lines.append(
            f"**Forecast Impact:** You're **on track** for your **{analysis['baseline_debt_free_date']}** debt-free target — keep funneling surplus cash to your highest-APR balance."
        )
    return "\n".join(lines)


def generate_weekly_spending_report(
    snapshot: Dict[str, Any],
    settings: Dict[str, str],
    end_date: Optional[date] = None,
) -> Tuple[Dict[str, Any], str, str]:
    """Compute weekly deviation analytics and generate a crisp Gemini narrative (with fast local fallback)."""
    analysis = compute_weekly_spending_analysis(snapshot, end_date=end_date)
    api_key = (settings.get("gemini_api_key") or "").strip()
    if not api_key:
        return analysis, _local_weekly_narrative(analysis), "local-analytics"

    prompt = (
        "Write a crisp, high-signal Weekly Spending & Habit Deviation Report for Justin based strictly on these verified numbers.\n"
        "Format in 3 short sections with bold labels and bullet points (max 180 words total, NO raw HTML):\n"
        "1. **Where Money Went:** Total spent vs 4-week average and top 2-3 categories.\n"
        "2. **Habit & Deviation Alerts:** Call out any abnormal spikes, emerging repeat merchants, or frequency creep that could turn into an unhealthy habit (or praise clean discipline if none).\n"
        "3. **Debt Forecast Impact & Next Week's Move:** State the exact payoff delay/interest cost if excess continues and give ONE specific dollar cap to hold next week.\n\n"
        f"DATA:\n{json.dumps(analysis, indent=2)}"
    )

    for model_cand in ("gemini-3-flash-preview", "gemini-3.5-flash-lite", "gemini-flash-lite-latest"):
        url = GEMINI_ENDPOINT_TMPL.format(model=model_cand, api_key=api_key)
        gen_cfg: Dict[str, Any] = {"temperature": 0.3, "maxOutputTokens": 450}
        if model_cand.startswith("gemini-3") or model_cand.startswith("gemini-4"):
            gen_cfg["thinkingConfig"] = {"thinkingLevel": "LOW"}
        payload = json.dumps(
            {
                "contents": [{"role": "user", "parts": [{"text": prompt}]}],
                "generationConfig": gen_cfg,
            }
        ).encode("utf-8")
        req = urllib.request.Request(url, data=payload, headers={"Content-Type": "application/json"}, method="POST")
        try:
            with urllib.request.urlopen(req, timeout=14.0) as resp:
                data = json.loads(resp.read().decode("utf-8"))
            parts = (data.get("candidates") or [{}])[0].get("content", {}).get("parts") or []
            text = "".join(p.get("text", "") for p in parts if not p.get("thought")).strip()
            if text:
                return analysis, text, model_cand
        except Exception:
            continue

    return analysis, _local_weekly_narrative(analysis), "local-analytics"
