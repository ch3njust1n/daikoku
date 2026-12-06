"""Real-time statistical spending regression & cash-flow optimization engine.

Implemented in pure Python (no external ML packages required):
1. Ridge-regularized Multiple Linear Regression (OLS normal equations) on daily
   discretionary spend to detect baseline burn, time trend, weekend lift, and
   post-payday spending spikes.
2. Per-category cumulative OLS linear regression to project end-of-month spend,
   flag over-pace categories, and estimate goodness of fit (R^2).
3. Cash-flow optimizer connecting concrete spending cuts directly to months &
   interest saved in the Debt Avalanche simulator.
"""

import calendar
from collections import defaultdict
from datetime import date, datetime, timedelta
import math
from typing import Any, Dict, List, Optional, Tuple

from finance_engine import simulate_debt_strategy


DISCRETIONARY_CATEGORIES = {
    "Dining Out",
    "Delivery & Coffee",
    "Shopping",
    "Entertainment",
    "Subscriptions",
    "Travel & Rideshare",
    "Personal Care",
    "Other",
}

ESSENTIAL_CATEGORIES = {
    "Housing & Rent",
    "Utilities",
    "Groceries",
    "Transportation",
    "Healthcare",
    "Insurance",
}


def _parse_date(val: str) -> Optional[date]:
    if not val:
        return None
    try:
        return datetime.strptime(val[:10], "%Y-%m-%d").date()
    except ValueError:
        return None


def _solve_linear_system(A: List[List[float]], b: List[float]) -> List[float]:
    """Solve Ax = b via Gaussian elimination with partial pivoting."""
    n = len(b)
    # Build augmented matrix
    M = [row[:] + [b[i]] for i, row in enumerate(A)]

    for col in range(n):
        # Partial pivoting
        pivot_row = max(range(col, n), key=lambda r: abs(M[r][col]))
        if abs(M[pivot_row][col]) < 1e-12:
            continue
        M[col], M[pivot_row] = M[pivot_row], M[col]
        pivot = M[col][col]
        for j in range(col, n + 1):
            M[col][j] /= pivot
        for r in range(n):
            if r != col:
                factor = M[r][col]
                if abs(factor) > 1e-15:
                    for j in range(col, n + 1):
                        M[r][j] -= factor * M[col][j]

    return [M[i][n] for i in range(n)]


def fit_ridge_multiple_regression(
    X: List[List[float]], y: List[float], ridge_lambda: float = 0.15
) -> Dict[str, Any]:
    """Fit y = X * beta using ridge-regularized OLS (intercept unpenalized)."""
    n = len(y)
    if n == 0 or not X:
        return {"beta": [], "r_squared": 0.0, "rmse": 0.0, "n": 0}
    p = len(X[0])

    # Compute X^T X and X^T y
    XtX = [[0.0 for _ in range(p)] for _ in range(p)]
    Xty = [0.0 for _ in range(p)]
    for i in range(n):
        row = X[i]
        yi = y[i]
        for j in range(p):
            Xty[j] += row[j] * yi
            rj = row[j]
            for k in range(p):
                XtX[j][k] += rj * row[k]

    # Ridge regularization on non-intercept terms (j >= 1)
    for j in range(1, p):
        XtX[j][j] += ridge_lambda
    XtX[0][0] += 1e-8  # tiny numerical stabilizer

    beta = _solve_linear_system(XtX, Xty)

    # Goodness of fit
    y_mean = sum(y) / n
    ss_tot = sum((yi - y_mean) ** 2 for yi in y)
    ss_res = 0.0
    for i in range(n):
        pred = sum(X[i][j] * beta[j] for j in range(p))
        ss_res += (y[i] - pred) ** 2

    r_squared = 1.0 - (ss_res / ss_tot) if ss_tot > 1e-9 else 0.0
    r_squared = max(0.0, min(1.0, r_squared))
    rmse = math.sqrt(ss_res / n) if n > 0 else 0.0

    return {
        "beta": [round(val, 4) for val in beta],
        "r_squared": round(r_squared, 3),
        "rmse": round(rmse, 2),
        "n": n,
    }


def fit_simple_ols(xs: List[float], ys: List[float]) -> Tuple[float, float, float]:
    """Fit y = intercept + slope * x. Returns (intercept, slope, r_squared)."""
    n = len(xs)
    if n < 2:
        slope = ys[0] / xs[0] if (n == 1 and xs[0] > 0) else 0.0
        return 0.0, slope, 0.0

    mean_x = sum(xs) / n
    mean_y = sum(ys) / n
    sxx = sum((x - mean_x) ** 2 for x in xs)
    if sxx < 1e-9:
        return mean_y, 0.0, 0.0

    sxy = sum((x - mean_x) * (y - mean_y) for x, y in zip(xs, ys))
    slope = sxy / sxx
    intercept = mean_y - slope * mean_x

    ss_tot = sum((y - mean_y) ** 2 for y in ys)
    ss_res = sum((y - (intercept + slope * x)) ** 2 for x, y in zip(xs, ys))
    r2 = 1.0 - (ss_res / ss_tot) if ss_tot > 1e-9 else 1.0
    return intercept, slope, max(0.0, min(1.0, r2))


def run_spending_analytics(
    transactions: List[Dict[str, Any]],
    budgets: List[Dict[str, Any]],
    debts: List[Dict[str, Any]],
    paycheck: Dict[str, Any],
    profile: Dict[str, Any],
    as_of: Optional[date] = None,
) -> Dict[str, Any]:
    """Run real-time spending aggregation, multi-factor regression, EOM projection,
    and debt-linked cash-flow optimization.
    """
    today = as_of or date.today()
    days_in_month = calendar.monthrange(today.year, today.month)[1]
    day_of_month = today.day
    days_remaining = max(1, days_in_month - day_of_month + 1)
    month_start = date(today.year, today.month, 1)
    lookback_start = today - timedelta(days=89)

    budget_map: Dict[str, float] = {
        b["category"]: max(0.0, float(b.get("monthly_limit") or 0.0)) for b in budgets
    }
    budget_type_map: Dict[str, str] = {
        b["category"]: b.get("kind", "discretionary") for b in budgets
    }

    # Filter expense transactions (exclude income & debt transfers from burn-rate)
    expenses: List[Tuple[date, Dict[str, Any]]] = []
    for tx in transactions:
        tx_type = (tx.get("tx_type") or "expense").lower()
        if tx_type != "expense":
            continue
        amt = abs(float(tx.get("amount") or 0.0))
        if amt <= 0:
            continue
        dt = _parse_date(tx.get("date", ""))
        if not dt or dt > today:
            continue
        expenses.append((dt, {**tx, "amount": amt}))

    # 1. Aggregate daily spend across lookback window & current month
    daily_total: Dict[date, float] = defaultdict(float)
    daily_discretionary: Dict[date, float] = defaultdict(float)
    daily_by_cat_mtd: Dict[str, Dict[int, float]] = defaultdict(lambda: defaultdict(float))
    hist_by_cat: Dict[str, float] = defaultdict(float)
    mtd_by_cat: Dict[str, float] = defaultdict(float)
    today_spend = 0.0
    last_7d_spend = 0.0

    hist_start_date: Optional[date] = None
    for dt, tx in expenses:
        cat = tx.get("category") or "Other"
        amt = tx["amount"]
        if dt >= lookback_start:
            if hist_start_date is None or dt < hist_start_date:
                hist_start_date = dt
            daily_total[dt] += amt
            is_disc = (
                budget_type_map.get(cat) == "discretionary"
                or (cat not in ESSENTIAL_CATEGORIES and cat != "Debt Payment")
            )
            if is_disc:
                daily_discretionary[dt] += amt
            hist_by_cat[cat] += amt
        if dt >= month_start:
            daily_by_cat_mtd[cat][dt.day] += amt
            mtd_by_cat[cat] += amt
        if dt == today:
            today_spend += amt
        if dt >= today - timedelta(days=6):
            last_7d_spend += amt

    # 2. Multiple Linear Regression on Daily Variable/Discretionary Spending
    # Features: [1, normalized_time_index, is_weekend (Fri/Sat/Sun), is_post_payday]
    regression_span_days = 0
    X_rows: List[List[float]] = []
    y_vals: List[float] = []
    daily_series: List[Dict[str, Any]] = []

    if hist_start_date is not None:
        span_start = max(lookback_start, hist_start_date)
        regression_span_days = (today - span_start).days + 1
        denom = max(1.0, float(regression_span_days - 1))
        for offset in range(regression_span_days):
            d = span_start + timedelta(days=offset)
            spend = daily_discretionary.get(d, 0.0)
            is_weekend = 1.0 if d.weekday() in (4, 5, 6) else 0.0  # Fri/Sat/Sun
            # Typical payday windows: 1st-3rd and 15th-17th of month
            is_post_payday = 1.0 if (1 <= d.day <= 3 or 15 <= d.day <= 17) else 0.0
            t_norm = offset / denom
            X_rows.append([1.0, t_norm, is_weekend, is_post_payday])
            y_vals.append(spend)
            daily_series.append(
                {
                    "date": d.isoformat(),
                    "discretionary": round(spend, 2),
                    "total": round(daily_total.get(d, 0.0), 2),
                    "is_weekend": bool(is_weekend),
                }
            )

    mlr = fit_ridge_multiple_regression(X_rows, y_vals, ridge_lambda=0.25)
    beta = mlr["beta"] if len(mlr["beta"]) == 4 else [0.0, 0.0, 0.0, 0.0]
    base_daily_burn, trend_effect, weekend_lift, payday_lift = beta

    # Compute predicted daily spend over remaining days of month using MLR
    predicted_remaining_disc = 0.0
    if regression_span_days >= 5:
        for rem_day in range(day_of_month + 1, days_in_month + 1):
            d = date(today.year, today.month, rem_day)
            t_future = 1.0 + ((d - today).days / max(1.0, float(regression_span_days)))
            # Dampen extrapolation far out
            t_future = min(1.35, t_future)
            is_wk = 1.0 if d.weekday() in (4, 5, 6) else 0.0
            is_pd = 1.0 if (1 <= d.day <= 3 or 15 <= d.day <= 17) else 0.0
            pred_d = max(0.0, base_daily_burn + trend_effect * t_future + weekend_lift * is_wk + payday_lift * is_pd)
            predicted_remaining_disc += pred_d

    # 3. Per-Category Cumulative OLS Regression & EOM Projections
    all_categories = sorted(set(budget_map.keys()) | set(mtd_by_cat.keys()) | set(hist_by_cat.keys()))
    hist_days = max(1, regression_span_days) if regression_span_days > 0 else 30

    category_forecasts: List[Dict[str, Any]] = []
    total_mtd = 0.0
    total_budget = 0.0
    total_projected_eom = 0.0
    total_disc_mtd = 0.0
    total_disc_budget = 0.0

    for cat in all_categories:
        mtd_val = mtd_by_cat.get(cat, 0.0)
        budget_limit = budget_map.get(cat, 0.0)
        hist_daily_avg = hist_by_cat.get(cat, 0.0) / max(1, hist_days)
        kind = budget_type_map.get(
            cat, "essential" if cat in ESSENTIAL_CATEGORIES else "discretionary"
        )

        # Build cumulative daily curve for current month (days 1..day_of_month)
        xs = []
        ys = []
        running = 0.0
        cat_days = daily_by_cat_mtd.get(cat, {})
        for d_idx in range(1, day_of_month + 1):
            running += cat_days.get(d_idx, 0.0)
            xs.append(float(d_idx))
            ys.append(running)

        intercept, slope, r2 = fit_simple_ols(xs, ys)
        ols_daily_rate = max(0.0, slope)

        # For fixed monthly categories (Rent/Utilities/Insurance/Subscriptions),
        # once billed, don't multiply rent by 30x if paid on day 1!
        is_lumpy_fixed = cat in {"Housing & Rent", "Utilities", "Insurance"}
        if is_lumpy_fixed:
            projected_eom = max(mtd_val, budget_limit if budget_limit > 0 else hist_daily_avg * days_in_month)
            effective_daily_rate = projected_eom / days_in_month
        else:
            # Blend current-month OLS slope with historical daily rate early in the month
            # so day 1–4 doesn't overreact to a single purchase.
            month_weight = min(1.0, day_of_month / 7.0)
            if hist_by_cat.get(cat, 0.0) <= 0:
                month_weight = 1.0
            blended_rate = month_weight * ols_daily_rate + (1.0 - month_weight) * hist_daily_avg
            remaining_days_after_today = max(0, days_in_month - day_of_month)
            projected_eom = max(mtd_val, mtd_val + blended_rate * remaining_days_after_today)
            effective_daily_rate = blended_rate

        variance = projected_eom - budget_limit if budget_limit > 0 else 0.0
        pct_of_budget_used = (mtd_val / budget_limit * 100.0) if budget_limit > 0 else 0.0
        pct_projected_of_budget = (projected_eom / budget_limit * 100.0) if budget_limit > 0 else 0.0

        # Trend vs historical 30-day average
        hist_monthly_equiv = hist_daily_avg * days_in_month
        trend_pct = (
            ((projected_eom - hist_monthly_equiv) / hist_monthly_equiv * 100.0)
            if hist_monthly_equiv > 10.0
            else 0.0
        )

        if budget_limit <= 0:
            status = "unbudgeted"
        elif mtd_val > budget_limit or projected_eom > budget_limit * 1.12:
            status = "over_pace"
        elif projected_eom > budget_limit * 0.92:
            status = "watch"
        else:
            status = "on_track"

        total_mtd += mtd_val
        total_budget += budget_limit
        total_projected_eom += projected_eom
        if kind == "discretionary":
            total_disc_mtd += mtd_val
            total_disc_budget += budget_limit

        category_forecasts.append(
            {
                "category": cat,
                "kind": kind,
                "actual_mtd": round(mtd_val, 2),
                "budget_limit": round(budget_limit, 2),
                "daily_burn_rate": round(effective_daily_rate, 2),
                "ols_slope": round(ols_daily_rate, 2),
                "ols_intercept": round(intercept, 2),
                "r_squared": round(r2, 3),
                "projected_eom": round(projected_eom, 2),
                "projected_variance": round(variance, 2),
                "pct_used": round(pct_of_budget_used, 1),
                "pct_projected": round(pct_projected_of_budget, 1),
                "trend_vs_history_pct": round(trend_pct, 1),
                "status": status,
            }
        )

    # Sort by highest projected overspend, then highest projected total
    category_forecasts.sort(
        key=lambda c: (-(c["projected_variance"] if c["budget_limit"] > 0 else 0.0), -c["projected_eom"])
    )

    # 4. Daily Safe-to-Spend (Discretionary focus)
    remaining_disc_budget = max(0.0, total_disc_budget - total_disc_mtd)
    daily_safe_to_spend = remaining_disc_budget / days_remaining if days_remaining > 0 else 0.0

    # 5. Cash-Flow Optimization Recommendations linked to Debt Payoff Engine
    base_extra_debt = max(0.0, float(profile.get("extra_debt_payment") or 0.0))
    base_debt_sim = simulate_debt_strategy(debts, extra_monthly=base_extra_debt, strategy="avalanche")

    recommendations: List[Dict[str, Any]] = []
    # Find top reducible discretionary categories
    reducible = [
        c
        for c in category_forecasts
        if c["kind"] == "discretionary" and c["projected_eom"] >= 40.0
    ]
    reducible.sort(
        key=lambda c: (max(0.0, c["projected_variance"]) * 1.5 + c["projected_eom"] * 0.35),
        reverse=True,
    )

    for cat_info in reducible[:4]:
        proj = cat_info["projected_eom"]
        limit = cat_info["budget_limit"]
        if limit > 0 and proj > limit * 1.05:
            # Suggest bringing down to budget (or 25% cut if budget is tiny)
            target_cut = min(proj * 0.45, max(proj - limit, proj * 0.20))
            reason = f"Trending ${proj:,.0f}/mo vs ${limit:,.0f} budget (+${proj - limit:,.0f} over pace)"
        else:
            target_cut = round(proj * 0.25, 0)
            reason = f"High discretionary spend (${proj:,.0f}/mo projected)"

        target_cut = round(max(15.0, target_cut), 0)
        cut_pct = round((target_cut / proj) * 100.0, 0) if proj > 0 else 0.0

        new_sim = simulate_debt_strategy(
            debts, extra_monthly=base_extra_debt + target_cut, strategy="avalanche"
        )
        months_saved = max(0, base_debt_sim["months"] - new_sim["months"])
        interest_saved = max(0.0, round(base_debt_sim["total_interest"] - new_sim["total_interest"], 2))

        recommendations.append(
            {
                "category": cat_info["category"],
                "current_projected": round(proj, 2),
                "budget_limit": round(limit, 2),
                "suggested_monthly_cut": target_cut,
                "cut_pct": cut_pct,
                "new_target": round(max(0.0, proj - target_cut), 2),
                "reason": reason,
                "debt_months_saved": months_saved,
                "debt_interest_saved": interest_saved,
                "new_debt_free_date": new_sim["payoff_date"],
            }
        )

    # Combined optimization impact if all top recommendations are adopted
    total_reducible_monthly = sum(r["suggested_monthly_cut"] for r in recommendations)
    combined_sim = simulate_debt_strategy(
        debts, extra_monthly=base_extra_debt + total_reducible_monthly, strategy="avalanche"
    )

    # Behavioral insights derived from the Multiple Linear Regression coefficients
    behavioral_insights: List[str] = []
    if regression_span_days >= 7:
        if weekend_lift > 8.0:
            behavioral_insights.append(
                f"Weekend Spike Detected: You spend ~${weekend_lift:,.2f}/day MORE on Fri–Sun than Mon–Thu (about ${weekend_lift * 12:,.0f}/mo extra)."
            )
        elif weekend_lift < -8.0:
            behavioral_insights.append(
                f"Weekday Spending Higher: Your Mon–Thu discretionary spend runs ~${abs(weekend_lift):,.2f}/day higher than weekends (likely work lunches/commute)."
            )
        if payday_lift > 10.0:
            behavioral_insights.append(
                f"Post-Payday Surge: Discretionary spending jumps by ~${payday_lift:,.2f}/day in the 3 days right after payday. Auto-transferring debt payments on payday can eliminate this leak."
            )
        if trend_effect > 6.0:
            behavioral_insights.append(
                f"Upward Spend Drift: Your daily burn trend is accelerating (+${trend_effect:,.2f}/day across the lookback window)."
            )
        elif trend_effect < -6.0:
            behavioral_insights.append(
                f"Positive Momentum: Your daily discretionary burn trend is moving downward (-${abs(trend_effect):,.2f}/day across the lookback window)."
            )
    else:
        behavioral_insights.append(
            "Log at least 7 days of purchases (or import a bank CSV) to unlock weekend & post-payday spending pattern detection."
        )

    return {
        "as_of": today.isoformat(),
        "day_of_month": day_of_month,
        "days_in_month": days_in_month,
        "days_remaining": days_remaining,
        "summary": {
            "today_spend": round(today_spend, 2),
            "last_7d_spend": round(last_7d_spend, 2),
            "mtd_total_spend": round(total_mtd, 2),
            "total_monthly_budget": round(total_budget, 2),
            "projected_eom_total": round(total_projected_eom, 2),
            "projected_eom_variance": round(total_projected_eom - total_budget, 2),
            "mtd_discretionary_spend": round(total_disc_mtd, 2),
            "discretionary_budget": round(total_disc_budget, 2),
            "remaining_discretionary_budget": round(remaining_disc_budget, 2),
            "daily_safe_to_spend": round(daily_safe_to_spend, 2),
            "mlr_projected_eom_discretionary": round(total_disc_mtd + predicted_remaining_disc, 2)
            if regression_span_days >= 5
            else round(total_disc_mtd / max(1, day_of_month) * days_in_month, 2),
        },
        "regression_model": {
            "model_type": "Ridge-Regularized Multiple Linear Regression + Per-Category Cumulative OLS",
            "sample_days": regression_span_days,
            "r_squared": mlr["r_squared"],
            "rmse_daily": mlr["rmse"],
            "coefficients": {
                "intercept_baseline_daily": round(base_daily_burn, 2),
                "time_trend_delta": round(trend_effect, 2),
                "weekend_lift_daily": round(weekend_lift, 2),
                "post_payday_lift_daily": round(payday_lift, 2),
            },
            "equation": (
                f"DailySpend = ${base_daily_burn:.2f}"
                f" {'+' if trend_effect >= 0 else '-'} ${abs(trend_effect):.2f}·Trend"
                f" {'+' if weekend_lift >= 0 else '-'} ${abs(weekend_lift):.2f}·Weekend"
                f" {'+' if payday_lift >= 0 else '-'} ${abs(payday_lift):.2f}·PostPayday"
            ),
            "behavioral_insights": behavioral_insights,
        },
        "category_forecasts": category_forecasts,
        "optimization": {
            "top_recommendations": recommendations,
            "combined_monthly_savings": round(total_reducible_monthly, 2),
            "combined_months_saved": max(0, base_debt_sim["months"] - combined_sim["months"]),
            "combined_interest_saved": max(
                0.0, round(base_debt_sim["total_interest"] - combined_sim["total_interest"], 2)
            ),
            "combined_debt_free_date": combined_sim["payoff_date"],
        },
        "daily_series": daily_series[-35:],  # last 35 days for chart
    }
