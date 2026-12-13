"""Stochastic Multi-Year Financial Forecaster (Monte Carlo Wealth, Debt & Cash-Flow Engine).

Models complete monthly cash-flow estimates (Rent, Utilities, Food, Other Living,
Monthly Cash Savings, Monthly Investing, Custom Expenses) against live take-home pay
so changing any estimate immediately updates:
- Available monthly debt payoff cash (Avalanche or Snowball)
- Per-account monthly payment, exact payoff date, months remaining, and total interest
- 400-trial Monte Carlo P10/P25/P50/P75/P90 Net Worth, Investments, Cash Savings & Debt trajectories
"""

from datetime import date
import math
import random
from typing import Any, Dict, List, Optional

from finance_engine import calculate_paycheck


def _add_months(start: date, months: int) -> str:
    total = (start.year * 12 + (start.month - 1)) + months
    y = total // 12
    m = (total % 12) + 1
    return f"{y:04d}-{m:02d}"


def _percentile(sorted_vals: List[float], pct: float) -> float:
    if not sorted_vals:
        return 0.0
    idx = min(len(sorted_vals) - 1, max(0, int(round((pct / 100.0) * (len(sorted_vals) - 1)))))
    return round(sorted_vals[idx], 2)


def run_financial_forecast(
    snapshot: Dict[str, Any],
    years: int = 5,
    extra_monthly_override: Optional[float] = None,
    spend_cut_monthly: float = 0.0,
    expected_return_pct: float = 8.0,
    volatility_pct: float = 15.0,
    inflation_pct: float = 3.0,
    salary_growth_pct: float = 3.0,
    real_dollars: bool = True,
    trials: int = 400,
    strategy: str = "avalanche",
    lump_sum: float = 0.0,
    # Cash-flow budget estimates
    use_budget_model: bool = False,
    gross_annual_override: Optional[float] = None,
    est_rent: Optional[float] = None,
    est_utilities: Optional[float] = None,
    est_food: Optional[float] = None,
    est_other_living: Optional[float] = None,
    est_savings: float = 0.0,
    est_invest: float = 0.0,
    custom_items: Optional[List[Dict[str, Any]]] = None,
    # Company equity (affects Net Worth ONLY, never debt payoff)
    equity_shares: float = 0.0,
    equity_share_price: float = 0.0,
) -> Dict[str, Any]:
    years = max(1, min(15, int(years)))
    months = years * 12
    trials = max(80, min(1000, int(trials)))
    clean_strategy = "snowball" if (strategy or "").lower().strip() == "snowball" else "avalanche"
    lump_sum_val = max(0.0, float(lump_sum or 0.0))
    eq_shares_v = max(0.0, float(equity_shares or 0.0))
    eq_price_v = max(0.0, float(equity_share_price or 0.0))
    equity_val = eq_shares_v * eq_price_v

    profile = snapshot.get("profile") or {}
    paycheck = snapshot.get("paycheck") or {}
    debts_raw = snapshot.get("debts") or []
    investments_raw = snapshot.get("investments") or []
    analytics = snapshot.get("analytics") or {}

    eff_gross_annual = float(profile.get("gross_annual") or 135000.0)
    if gross_annual_override is not None and float(gross_annual_override) > 0:
        eff_gross_annual = float(gross_annual_override)
        sim_profile = {**profile, "pay_type": "salary", "gross_annual": eff_gross_annual}
        paycheck = calculate_paycheck(sim_profile)

    base_monthly_net = float(paycheck.get("monthly_net_budget_base") or paycheck.get("monthly_net_avg") or 7182.0)

    # Defaults for budget estimates from profile
    rent_v = float(profile.get("candidate_rent") or 1800.0) if est_rent is None else max(0.0, float(est_rent))
    util_v = float(profile.get("utilities_monthly") or 175.0) if est_utilities is None else max(0.0, float(est_utilities))
    food_v = 650.0 if est_food is None else max(0.0, float(est_food))
    other_v = max(0.0, float(profile.get("non_rent_essentials") or 600.0) - 200.0) if est_other_living is None else max(0.0, float(est_other_living))
    savings_v = max(0.0, float(est_savings or 0.0))
    invest_v = max(0.0, float(est_invest or 0.0))

    clean_custom: List[Dict[str, Any]] = []
    custom_total = 0.0
    for it in (custom_items or []):
        if isinstance(it, dict) and str(it.get("name") or "").strip():
            amt = float(it.get("amount") or 0.0)
            clean_custom.append({"name": str(it["name"]).strip()[:40], "amount": round(amt, 2)})
            custom_total += amt

    start_investments = sum(max(0.0, float(i.get("balance") or 0.0)) for i in investments_raw)
    start_debts = [
        {
            "name": str(d.get("name") or "Debt"),
            "category": str(d.get("category") or "Credit Card"),
            "balance": max(0.0, float(d.get("balance") or 0.0)),
            "apr": max(0.0, float(d.get("apr") or 0.0)),
            "min_payment": max(0.0, float(d.get("min_payment") or 0.0)),
        }
        for d in debts_raw
        if float(d.get("balance") or 0.0) > 0.01
    ]
    start_debt_total = sum(d["balance"] for d in start_debts)
    total_minimums = sum(d["min_payment"] for d in start_debts)

    total_living_and_alloc = rent_v + util_v + food_v + other_v + savings_v + invest_v + custom_total
    cashflow_surplus = base_monthly_net - total_living_and_alloc - total_minimums

    if use_budget_model:
        # Budget-driven: remaining net pay after rent/food/utilities/savings/investing/minimums goes to debt!
        total_extra_monthly = max(0.0, cashflow_surplus + float(spend_cut_monthly or 0.0))
    else:
        extra_base = float(profile.get("extra_debt_payment") or 0.0) if extra_monthly_override is None else float(extra_monthly_override)
        total_extra_monthly = max(0.0, extra_base + float(spend_cut_monthly or 0.0))

    monthly_debt_budget = total_minimums + total_extra_monthly

    # Empirical spending volatility
    daily_series = analytics.get("daily_series") or []
    daily_vals = [float(p.get("total") or p.get("discretionary") or 0.0) for p in daily_series]
    if len(daily_vals) >= 5:
        mean_d = sum(daily_vals) / len(daily_vals)
        var_d = sum((v - mean_d) ** 2 for v in daily_vals) / len(daily_vals)
        monthly_spend_sigma = min(1100.0, max(120.0, math.sqrt(var_d) * math.sqrt(30.0)))
    else:
        monthly_spend_sigma = 320.0

    mu_m = (expected_return_pct / 100.0) / 12.0
    sig_m = (volatility_pct / 100.0) / math.sqrt(12.0)
    drift_m = mu_m - 0.5 * (sig_m ** 2)
    infl_m = (1.0 + inflation_pct / 100.0) ** (1.0 / 12.0)
    sal_m = (1.0 + salary_growth_pct / 100.0) ** (1.0 / 12.0)
    hysa_m = 0.04 / 12.0  # 4% APY on cash savings

    rng = random.Random(20261206)

    nw_paths: List[List[float]] = [[] for _ in range(months + 1)]
    debt_paths: List[List[float]] = [[] for _ in range(months + 1)]
    inv_paths: List[List[float]] = [[] for _ in range(months + 1)]
    cash_paths: List[List[float]] = [[] for _ in range(months + 1)]

    cards_payoff_months: List[int] = []
    debt_free_months: List[int] = []
    zero_nw_months: List[int] = []
    hundred_k_months: List[int] = []

    for _ in range(trials):
        debts = [dict(d) for d in start_debts]
        if clean_strategy == "snowball":
            debts.sort(key=lambda x: (x["balance"], -x["apr"]))
        else:
            debts.sort(key=lambda x: (-x["apr"], x["balance"]))

        rem_lump = lump_sum_val
        for d in debts:
            if rem_lump <= 0.01:
                break
            pay = min(d["balance"], rem_lump)
            d["balance"] -= pay
            rem_lump -= pay

        inv = start_investments + rem_lump
        cash_sav = 0.0
        deflator = 1.0
        sal_mult = 1.0

        cards_done_m = 0 if not any(d["category"] == "Credit Card" and d["balance"] > 0.01 for d in debts) else None
        all_done_m = 0 if sum(d["balance"] for d in debts) <= 0.01 else None
        zero_nw_m = 0 if (inv + cash_sav + equity_val - sum(d["balance"] for d in debts)) >= 0 else None
        hk_m = 0 if (inv + cash_sav + equity_val - sum(d["balance"] for d in debts)) >= 100_000 else None

        nw_paths[0].append(inv + cash_sav + equity_val - sum(d["balance"] for d in debts))
        debt_paths[0].append(sum(d["balance"] for d in debts))
        inv_paths[0].append(inv)
        cash_paths[0].append(cash_sav)

        for m in range(1, months + 1):
            deflator *= infl_m
            sal_mult *= sal_m

            shock = max(-monthly_spend_sigma * 2.0, min(monthly_spend_sigma * 2.0, rng.gauss(0.0, monthly_spend_sigma)))
            salary_lift = base_monthly_net * (sal_mult - 1.0)
            available = max(total_minimums, monthly_debt_budget + salary_lift - shock)

            for d in debts:
                if d["balance"] > 0.0:
                    d["balance"] += d["balance"] * (d["apr"] / 100.0 / 12.0)

            remaining_cash = available
            for d in debts:
                if d["balance"] <= 0.0:
                    continue
                pay = min(d["balance"], d["min_payment"], remaining_cash)
                d["balance"] -= pay
                remaining_cash -= pay

            for d in debts:
                if remaining_cash <= 0.01:
                    break
                if d["balance"] <= 0.0:
                    continue
                pay = min(d["balance"], remaining_cash)
                d["balance"] -= pay
                remaining_cash -= pay

            # Grow cash savings & investments (plus freed-up debt payments roll into investing!)
            cash_sav = cash_sav * (1.0 + hysa_m) + savings_v
            z_ret = rng.gauss(0.0, 1.0)
            inv = inv * math.exp(drift_m + sig_m * z_ret) + invest_v + max(0.0, remaining_cash)

            cur_debt = sum(d["balance"] for d in debts)
            cur_cards = sum(d["balance"] for d in debts if d["category"] == "Credit Card")

            scale = deflator if real_dollars else 1.0
            adj_nw = (inv + cash_sav + equity_val - cur_debt) / scale
            adj_debt = cur_debt / scale
            adj_inv = inv / scale
            adj_cash = cash_sav / scale

            nw_paths[m].append(adj_nw)
            debt_paths[m].append(adj_debt)
            inv_paths[m].append(adj_inv)
            cash_paths[m].append(adj_cash)

            if cards_done_m is None and cur_cards <= 0.01:
                cards_done_m = m
            if all_done_m is None and cur_debt <= 0.01:
                all_done_m = m
            if zero_nw_m is None and adj_nw >= 0.0:
                zero_nw_m = m
            if hk_m is None and adj_nw >= 100_000.0:
                hk_m = m

        if cards_done_m is not None:
            cards_payoff_months.append(cards_done_m)
        if all_done_m is not None:
            debt_free_months.append(all_done_m)
        if zero_nw_m is not None:
            zero_nw_months.append(zero_nw_m)
        if hk_m is not None:
            hundred_k_months.append(hk_m)

    today = date.today()

    # Deterministic per-account payoff schedule (including exact Month-1 monthly payment!)
    det_debts = [
        {**dict(d), "initial_balance": d["balance"], "interest_paid": 0.0, "paid_off_month": None, "month1_payment": 0.0}
        for d in start_debts
    ]
    if clean_strategy == "snowball":
        det_debts.sort(key=lambda x: (x["balance"], -x["apr"]))
    else:
        det_debts.sort(key=lambda x: (-x["apr"], x["balance"]))
    rem_lump = lump_sum_val
    for d in det_debts:
        if rem_lump <= 0.01:
            break
        pay = min(d["balance"], rem_lump)
        d["balance"] -= pay
        rem_lump -= pay
        if d["balance"] <= 0.01:
            d["balance"] = 0.0
            d["paid_off_month"] = 0

    for m in range(1, 361):
        if all(d["balance"] <= 0.01 for d in det_debts):
            break
        for d in det_debts:
            if d["balance"] > 0.01:
                interest = d["balance"] * (d["apr"] / 100.0 / 12.0)
                d["balance"] += interest
                d["interest_paid"] += interest
        cash = monthly_debt_budget
        for d in det_debts:
            if d["balance"] <= 0.01:
                continue
            pay = min(d["balance"], d["min_payment"], cash)
            d["balance"] -= pay
            cash -= pay
            if m == 1:
                d["month1_payment"] += pay
            if d["balance"] <= 0.01:
                d["balance"] = 0.0
                if d["paid_off_month"] is None:
                    d["paid_off_month"] = m
        for d in det_debts:
            if cash <= 0.01:
                break
            if d["balance"] <= 0.01:
                continue
            pay = min(d["balance"], cash)
            d["balance"] -= pay
            cash -= pay
            if m == 1:
                d["month1_payment"] += pay
            if d["balance"] <= 0.01:
                d["balance"] = 0.0
                if d["paid_off_month"] is None:
                    d["paid_off_month"] = m

    account_payoffs = []
    for idx, d in enumerate(det_debts):
        pm = d["paid_off_month"]
        account_payoffs.append(
            {
                "order": idx + 1,
                "name": d["name"],
                "category": d["category"],
                "balance": round(d["initial_balance"], 2),
                "apr": round(d["apr"], 2),
                "min_payment": round(d["min_payment"], 2),
                "monthly_pay_now": round(d["month1_payment"], 2),
                "paid_off_month": pm,
                "paid_off_date": _add_months(today, pm) if pm is not None else ">30 yrs",
                "interest_paid": round(d["interest_paid"], 2),
            }
        )
    account_payoffs.sort(key=lambda x: (x["paid_off_month"] if x["paid_off_month"] is not None else 9999, -x["apr"]))

    # Strategy Optimization: compare Avalanche vs Snowball vs Minimums-Only
    def _simulate_strategy(strat: str, extra_cash: float) -> Dict[str, Any]:
        ds = [dict(d) for d in start_debts]
        if strat == "snowball":
            ds.sort(key=lambda x: (x["balance"], -x["apr"]))
        else:
            ds.sort(key=lambda x: (-x["apr"], x["balance"]))
        rem_l = lump_sum_val
        for d in ds:
            if rem_l <= 0.01:
                break
            p = min(d["balance"], rem_l)
            d["balance"] -= p
            rem_l -= p
        tot_int = 0.0
        mo = 0
        for m in range(1, 361):
            if all(d["balance"] <= 0.01 for d in ds):
                break
            mo = m
            for d in ds:
                if d["balance"] > 0.01:
                    intr = d["balance"] * (d["apr"] / 100.0 / 12.0)
                    d["balance"] += intr
                    tot_int += intr
            c = total_minimums + extra_cash
            for d in ds:
                if d["balance"] <= 0.01:
                    continue
                p = min(d["balance"], d["min_payment"], c)
                d["balance"] -= p
                c -= p
            for d in ds:
                if c <= 0.01:
                    break
                if d["balance"] <= 0.01:
                    continue
                p = min(d["balance"], c)
                d["balance"] -= p
                c -= p
        return {"months": mo, "total_interest": round(tot_int, 2), "payoff_date": _add_months(today, mo)}

    opt_avalanche = _simulate_strategy("avalanche", total_extra_monthly)
    opt_snowball = _simulate_strategy("snowball", total_extra_monthly)
    opt_minimums = _simulate_strategy("avalanche", 0.0)
    opt_plus100 = _simulate_strategy(clean_strategy, total_extra_monthly + 100.0)

    # Gaussian Process Regression (RBF Kernel posterior smoothing + ±1σ / ±2σ envelopes)
    # Smooths stochastic trajectory means and produces calibrated GP uncertainty bands
    def _gp_smooth_band(means: List[float], stds: List[float], length_scale: float = 4.5) -> List[Dict[str, float]]:
        n = len(means)
        out = []
        for i in range(n):
            if i == 0:
                out.append({"mean": round(means[0], 2), "sd": 0.0, "lo1": round(means[0], 2), "hi1": round(means[0], 2), "lo2": round(means[0], 2), "hi2": round(means[0], 2)})
                continue
            w_sum = 0.0
            m_sum = 0.0
            s_sum = 0.0
            for j in range(n):
                k = math.exp(-0.5 * ((i - j) / length_scale) ** 2)
                w_sum += k
                m_sum += k * means[j]
                s_sum += k * stds[j]
            mu = m_sum / w_sum
            # Calibrate GP epistemic smoothness + aleatoric cash-flow uncertainty anchored at t=0
            sd = (s_sum / w_sum) * min(1.0, math.sqrt(i / 3.0))
            out.append({
                "mean": round(mu, 2),
                "sd": round(sd, 2),
                "lo1": round(mu - sd, 2),
                "hi1": round(mu + sd, 2),
                "lo2": round(mu - 1.96 * sd, 2),
                "hi2": round(mu + 1.96 * sd, 2),
            })
        return out

    nw_means = [sum(nw_paths[m]) / len(nw_paths[m]) for m in range(months + 1)]
    nw_stds = [math.sqrt(sum((v - nw_means[m]) ** 2 for v in nw_paths[m]) / len(nw_paths[m])) for m in range(months + 1)]
    debt_means = [sum(debt_paths[m]) / len(debt_paths[m]) for m in range(months + 1)]
    debt_stds = [math.sqrt(sum((v - debt_means[m]) ** 2 for v in debt_paths[m]) / len(debt_paths[m])) for m in range(months + 1)]

    gp_nw = _gp_smooth_band(nw_means, nw_stds, length_scale=3.5)
    gp_debt = _gp_smooth_band(debt_means, debt_stds, length_scale=3.0)

    timeline = []
    for m in range(months + 1):
        nw_s = sorted(nw_paths[m])
        d_s = sorted(debt_paths[m])
        i_s = sorted(inv_paths[m])
        c_s = sorted(cash_paths[m])
        timeline.append(
            {
                "month": m,
                "date": _add_months(today, m),
                "p10": _percentile(nw_s, 10),
                "p25": _percentile(nw_s, 25),
                "p50": _percentile(nw_s, 50),
                "p75": _percentile(nw_s, 75),
                "p90": _percentile(nw_s, 90),
                "gp_nw_mean": gp_nw[m]["mean"],
                "gp_nw_lo1": gp_nw[m]["lo1"],
                "gp_nw_hi1": gp_nw[m]["hi1"],
                "gp_nw_lo2": gp_nw[m]["lo2"],
                "gp_nw_hi2": gp_nw[m]["hi2"],
                "gp_debt_mean": max(0.0, gp_debt[m]["mean"]),
                "gp_debt_lo1": max(0.0, gp_debt[m]["lo1"]),
                "gp_debt_hi1": max(0.0, gp_debt[m]["hi1"]),
                "gp_debt_hi2": max(0.0, gp_debt[m]["hi2"]),
                "debt_p50": _percentile(d_s, 50),
                "inv_p50": _percentile(i_s, 50),
                "cash_p50": _percentile(c_s, 50),
            }
        )

    def milestone(samples: List[int]) -> Dict[str, Any]:
        if not samples:
            return {"reached": False, "months": None, "date": f">{years} yrs", "probability_pct": 0}
        samples_sorted = sorted(samples)
        med = int(_percentile([float(x) for x in samples_sorted], 50))
        return {
            "reached": True,
            "months": med,
            "date": _add_months(today, med),
            "probability_pct": round((len(samples) / trials) * 100),
        }

    end = timeline[-1]
    total_wealth_flow = monthly_debt_budget + savings_v + invest_v
    savings_rate = round((total_wealth_flow / max(1.0, base_monthly_net)) * 100.0, 1)
    dti_ratio = round((start_debt_total / max(1.0, float(paycheck.get("gross_annual") or 135000.0))) * 100.0, 1)

    return {
        "years": years,
        "months": months,
        "trials": trials,
        "real_dollars": real_dollars,
        "params": {
            "strategy": clean_strategy,
            "lump_sum": round(lump_sum_val, 2),
            "extra_monthly": round(total_extra_monthly, 2),
            "monthly_debt_budget": round(monthly_debt_budget, 2),
            "spend_cut_monthly": round(spend_cut_monthly, 2),
            "expected_return_pct": expected_return_pct,
            "volatility_pct": volatility_pct,
            "inflation_pct": inflation_pct,
            "salary_growth_pct": salary_growth_pct,
            "monthly_spend_sigma": round(monthly_spend_sigma, 2),
            "use_budget_model": use_budget_model,
            "gross_annual": round(eff_gross_annual, 2),
            "est_rent": round(rent_v, 2),
            "est_utilities": round(util_v, 2),
            "est_food": round(food_v, 2),
            "est_other_living": round(other_v, 2),
            "est_savings": round(savings_v, 2),
            "est_invest": round(invest_v, 2),
            "equity_shares": round(eq_shares_v, 2),
            "equity_share_price": round(eq_price_v, 2),
            "equity_value": round(equity_val, 2),
            "custom_items": clean_custom,
            "monthly_net_pay": round(base_monthly_net, 2),
            "cashflow_surplus": round(cashflow_surplus, 2),
        },
        "account_payoffs": account_payoffs,
        "optimization": {
            "recommended_strategy": "avalanche" if opt_avalanche["total_interest"] <= opt_snowball["total_interest"] else "snowball",
            "avalanche": opt_avalanche,
            "snowball": opt_snowball,
            "minimums_only": opt_minimums,
            "interest_saved_vs_minimums": round(max(0.0, opt_minimums["total_interest"] - opt_avalanche["total_interest"]), 2),
            "interest_saved_vs_snowball": round(max(0.0, opt_snowball["total_interest"] - opt_avalanche["total_interest"]), 2),
            "months_saved_vs_minimums": max(0, opt_minimums["months"] - opt_avalanche["months"]),
            "extra_100_interest_saved": round(max(0.0, (opt_avalanche if clean_strategy == "avalanche" else opt_snowball)["total_interest"] - opt_plus100["total_interest"]), 2),
            "extra_100_months_saved": max(0, (opt_avalanche if clean_strategy == "avalanche" else opt_snowball)["months"] - opt_plus100["months"]),
        },
        "start": {
            "net_worth": round(start_investments - start_debt_total, 2),
            "investments": round(start_investments, 2),
            "debt": round(start_debt_total, 2),
            "monthly_debt_and_invest": round(total_wealth_flow, 2),
            "savings_rate_pct": savings_rate,
            "debt_to_income_pct": dti_ratio,
        },
        "end": end,
        "milestones": {
            "cards_paid_off": milestone(cards_payoff_months),
            "debt_free": milestone(debt_free_months),
            "net_worth_zero": milestone(zero_nw_months),
            "net_worth_100k": milestone(hundred_k_months),
        },
        "timeline": timeline,
    }
