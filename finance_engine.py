"""Core financial calculation engines: 2026 US Paycheck/Tax estimator,
Rent Affordability analyzer, and Debt Avalanche/Snowball simulator.
"""

from datetime import date
import math
from typing import Any, Dict, List, Optional, Tuple


# ---------------------------------------------------------------------------
# 2026 US Federal Income Tax Parameters (estimates based on IRS inflation tables)
# ---------------------------------------------------------------------------
FEDERAL_STD_DEDUCTION_2026: Dict[str, float] = {
    "single": 16100.0,
    "married_joint": 32200.0,
    "married_separate": 16100.0,
    "head_of_household": 24150.0,
}

FEDERAL_BRACKETS_2026: Dict[str, List[Tuple[float, float]]] = {
    "single": [
        (12400.0, 0.10),
        (50400.0, 0.12),
        (105700.0, 0.22),
        (201775.0, 0.24),
        (256225.0, 0.32),
        (640600.0, 0.35),
        (float("inf"), 0.37),
    ],
    "married_joint": [
        (24800.0, 0.10),
        (100800.0, 0.12),
        (211400.0, 0.22),
        (403550.0, 0.24),
        (512450.0, 0.32),
        (768700.0, 0.35),
        (float("inf"), 0.37),
    ],
    "married_separate": [
        (12400.0, 0.10),
        (50400.0, 0.12),
        (105700.0, 0.22),
        (201775.0, 0.24),
        (256225.0, 0.32),
        (384350.0, 0.35),
        (float("inf"), 0.37),
    ],
    "head_of_household": [
        (17700.0, 0.10),
        (67450.0, 0.12),
        (105700.0, 0.22),
        (201750.0, 0.24),
        (256200.0, 0.32),
        (640600.0, 0.35),
        (float("inf"), 0.37),
    ],
}

SS_WAGE_BASE_2026 = 184500.0
SS_RATE = 0.062
MEDICARE_RATE = 0.0145
ADDL_MEDICARE_RATE = 0.009

PAY_PERIODS_PER_YEAR: Dict[str, int] = {
    "weekly": 52,
    "biweekly": 26,
    "semimonthly": 24,
    "monthly": 12,
}

# ---------------------------------------------------------------------------
# State Income Tax Tables (Single filer base; MFJ roughly doubles bracket thresholds)
# Covers all 50 states + DC for solid paycheck estimation.
# ---------------------------------------------------------------------------
NO_TAX_STATES = {"AK", "FL", "NH", "NV", "SD", "TN", "TX", "WA", "WY"}

FLAT_TAX_STATES: Dict[str, Tuple[float, float]] = {
    # state: (rate, single_std_deduction)
    "AZ": (0.025, 14600.0),
    "CO": (0.044, 15000.0),
    "GA": (0.0519, 12000.0),
    "IA": (0.038, 0.0),
    "ID": (0.053, 14600.0),
    "IL": (0.0495, 2775.0),
    "IN": (0.0295, 1000.0),
    "KY": (0.035, 3270.0),
    "LA": (0.030, 12500.0),
    "MA": (0.050, 4400.0),
    "MI": (0.0425, 5600.0),
    "MS": (0.040, 10000.0),
    "NC": (0.0399, 12750.0),
    "PA": (0.0307, 0.0),
    "UT": (0.045, 0.0),
}

PROGRESSIVE_STATE_TABLES: Dict[str, Dict[str, Any]] = {
    "CA": {
        "std_deduction": 5706.0,
        "exemption_credit": 153.0,  # CA personal exemption credit (DE 4: 1 allowance)
        "sdi_rate": 0.013,  # CA SDI (no wage cap starting 2024+)
        "brackets": [
            (10756.0, 0.01),
            (25499.0, 0.02),
            (40245.0, 0.04),
            (55866.0, 0.06),
            (70606.0, 0.08),
            (360659.0, 0.093),
            (432787.0, 0.103),
            (721314.0, 0.113),
            (1000000.0, 0.123),
            (float("inf"), 0.133),
        ],
    },
    "NY": {
        "std_deduction": 8000.0,
        "brackets": [
            (8500.0, 0.04),
            (11700.0, 0.045),
            (13900.0, 0.0525),
            (80650.0, 0.055),
            (215400.0, 0.06),
            (1077550.0, 0.0685),
            (5000000.0, 0.0965),
            (float("inf"), 0.103),
        ],
    },
    "NJ": {
        "std_deduction": 1000.0,
        "brackets": [
            (20000.0, 0.014),
            (35000.0, 0.0175),
            (40000.0, 0.035),
            (75000.0, 0.05525),
            (500000.0, 0.0637),
            (1000000.0, 0.0897),
            (float("inf"), 0.1075),
        ],
    },
    "OR": {
        "std_deduction": 2800.0,
        "brackets": [
            (4400.0, 0.0475),
            (11050.0, 0.0675),
            (125000.0, 0.0875),
            (float("inf"), 0.099),
        ],
    },
    "VA": {
        "std_deduction": 8500.0,
        "brackets": [
            (3000.0, 0.02),
            (5000.0, 0.03),
            (17000.0, 0.05),
            (float("inf"), 0.0575),
        ],
    },
    "MD": {
        "std_deduction": 2700.0,
        "brackets": [
            (1000.0, 0.02),
            (2000.0, 0.03),
            (3000.0, 0.04),
            (100000.0, 0.0475),
            (125000.0, 0.05),
            (150000.0, 0.0525),
            (250000.0, 0.055),
            (float("inf"), 0.0575),
        ],
    },
    "MN": {
        "std_deduction": 14950.0,
        "brackets": [
            (32570.0, 0.0535),
            (106990.0, 0.068),
            (198630.0, 0.0785),
            (float("inf"), 0.0985),
        ],
    },
    "WI": {
        "std_deduction": 13560.0,
        "brackets": [
            (14680.0, 0.035),
            (29370.0, 0.044),
            (323290.0, 0.053),
            (float("inf"), 0.0765),
        ],
    },
    "OH": {
        "std_deduction": 2400.0,
        "brackets": [
            (26050.0, 0.0),
            (100000.0, 0.0275),
            (float("inf"), 0.035),
        ],
    },
    "CT": {
        "std_deduction": 0.0,
        "brackets": [
            (10000.0, 0.02),
            (50000.0, 0.045),
            (100000.0, 0.055),
            (200000.0, 0.06),
            (250000.0, 0.065),
            (500000.0, 0.069),
            (float("inf"), 0.0699),
        ],
    },
    "DC": {
        "std_deduction": 14600.0,
        "brackets": [
            (10000.0, 0.04),
            (40000.0, 0.06),
            (60000.0, 0.065),
            (250000.0, 0.085),
            (500000.0, 0.0925),
            (1000000.0, 0.0975),
            (float("inf"), 0.1075),
        ],
    },
    "AL": {"std_deduction": 3000.0, "brackets": [(500.0, 0.02), (3000.0, 0.04), (float("inf"), 0.05)]},
    "AR": {"std_deduction": 2410.0, "brackets": [(5300.0, 0.02), (10500.0, 0.03), (float("inf"), 0.039)]},
    "DE": {"std_deduction": 3250.0, "brackets": [(2000.0, 0.0), (5000.0, 0.022), (10000.0, 0.039), (20000.0, 0.048), (25000.0, 0.052), (60000.0, 0.0555), (float("inf"), 0.066)]},
    "HI": {"std_deduction": 4400.0, "brackets": [(9600.0, 0.014), (14400.0, 0.032), (19200.0, 0.055), (24000.0, 0.064), (36000.0, 0.068), (48000.0, 0.072), (125000.0, 0.076), (175000.0, 0.079), (225000.0, 0.0825), (325000.0, 0.09), (float("inf"), 0.11)]},
    "KS": {"std_deduction": 3605.0, "brackets": [(23000.0, 0.052), (float("inf"), 0.0558)]},
    "ME": {"std_deduction": 14600.0, "brackets": [(26800.0, 0.058), (63450.0, 0.0675), (float("inf"), 0.0715)]},
    "MO": {"std_deduction": 14600.0, "brackets": [(1313.0, 0.0), (2626.0, 0.02), (3939.0, 0.025), (5252.0, 0.03), (6565.0, 0.035), (7878.0, 0.04), (9191.0, 0.045), (float("inf"), 0.047)]},
    "MT": {"std_deduction": 14600.0, "brackets": [(20500.0, 0.047), (float("inf"), 0.059)]},
    "ND": {"std_deduction": 14600.0, "brackets": [(44725.0, 0.0), (225975.0, 0.0195), (float("inf"), 0.025)]},
    "NE": {"std_deduction": 8600.0, "brackets": [(4030.0, 0.0246), (24120.0, 0.0351), (38870.0, 0.0455), (float("inf"), 0.0455)]},
    "NM": {"std_deduction": 14600.0, "brackets": [(5500.0, 0.017), (11000.0, 0.032), (16000.0, 0.047), (210000.0, 0.049), (float("inf"), 0.059)]},
    "OK": {"std_deduction": 6350.0, "brackets": [(1000.0, 0.0025), (2500.0, 0.0075), (3750.0, 0.0175), (4900.0, 0.0275), (7200.0, 0.0375), (float("inf"), 0.0475)]},
    "RI": {"std_deduction": 10900.0, "brackets": [(77450.0, 0.0375), (176050.0, 0.0475), (float("inf"), 0.0599)]},
    "SC": {"std_deduction": 14600.0, "brackets": [(3460.0, 0.0), (17330.0, 0.03), (float("inf"), 0.062)]},
    "VT": {"std_deduction": 7000.0, "brackets": [(47900.0, 0.0335), (116000.0, 0.066), (242000.0, 0.076), (float("inf"), 0.0875)]},
    "WV": {"std_deduction": 2000.0, "brackets": [(10000.0, 0.0222), (25000.0, 0.0296), (40000.0, 0.0333), (60000.0, 0.0444), (float("inf"), 0.0482)]},
}

US_STATES = sorted(list(NO_TAX_STATES | set(FLAT_TAX_STATES.keys()) | set(PROGRESSIVE_STATE_TABLES.keys())))


def _apply_brackets(taxable: float, brackets: List[Tuple[float, float]]) -> Tuple[float, float]:
    """Compute progressive tax and marginal rate for a taxable income amount."""
    if taxable <= 0:
        return 0.0, brackets[0][1] if brackets else 0.0
    tax = 0.0
    prev_limit = 0.0
    marginal = brackets[0][1]
    for upper, rate in brackets:
        if taxable <= prev_limit:
            break
        chunk = min(taxable, upper) - prev_limit
        if chunk > 0:
            tax += chunk * rate
            marginal = rate
        prev_limit = upper
    return tax, marginal


def calculate_state_tax(
    state_code: str,
    state_taxable_gross: float,
    gross_annual: float,
    filing_status: str = "single",
) -> Tuple[float, float, float]:
    """Return (state_income_tax, state_sdi_tax, state_marginal_rate)."""
    st = (state_code or "CA").upper().strip()
    is_joint = filing_status == "married_joint"
    mult = 2.0 if is_joint else 1.0

    if st in NO_TAX_STATES:
        return 0.0, 0.0, 0.0

    if st in FLAT_TAX_STATES:
        rate, std_ded = FLAT_TAX_STATES[st]
        taxable = max(0.0, state_taxable_gross - std_ded * mult)
        return taxable * rate, 0.0, rate

    table = PROGRESSIVE_STATE_TABLES.get(st)
    if not table:
        # Conservative fallback if unknown code
        taxable = max(0.0, state_taxable_gross - 10000.0 * mult)
        return taxable * 0.045, 0.0, 0.045

    std_ded = table["std_deduction"] * mult
    taxable = max(0.0, state_taxable_gross - std_ded)
    scaled_brackets = [
        (limit * mult if not math.isinf(limit) else limit, rate)
        for limit, rate in table["brackets"]
    ]
    tax, marginal = _apply_brackets(taxable, scaled_brackets)
    exemption_credit = table.get("exemption_credit", 0.0) * mult
    tax = max(0.0, tax - exemption_credit)
    sdi = gross_annual * table.get("sdi_rate", 0.0)
    return tax, sdi, marginal


def calculate_paycheck(profile: Dict[str, Any]) -> Dict[str, Any]:
    """Calculate per-paycheck, monthly, and annual after-tax take-home pay."""
    pay_type = profile.get("pay_type", "salary")
    if pay_type == "hourly":
        hourly_rate = max(0.0, float(profile.get("hourly_rate") or 0.0))
        hours_per_week = max(0.0, float(profile.get("hours_per_week") or 40.0))
        gross_annual = hourly_rate * hours_per_week * 52.0
    else:
        gross_annual = max(0.0, float(profile.get("gross_annual") or 0.0))

    pay_frequency = profile.get("pay_frequency", "biweekly")
    periods = PAY_PERIODS_PER_YEAR.get(pay_frequency, 26)
    filing_status = profile.get("filing_status", "single")
    if filing_status not in FEDERAL_BRACKETS_2026:
        filing_status = "single"
    state = (profile.get("state") or "CA").upper().strip()

    retirement_pct = max(0.0, min(100.0, float(profile.get("retirement_401k_pct") or 0.0)))
    health_per_paycheck = max(0.0, float(profile.get("health_insurance_per_paycheck") or 0.0))
    hsa_per_paycheck = max(0.0, float(profile.get("hsa_per_paycheck") or 0.0))
    other_pretax_per_paycheck = max(0.0, float(profile.get("other_pretax_per_paycheck") or 0.0))
    posttax_per_paycheck = max(0.0, float(profile.get("posttax_per_paycheck") or 0.0))
    local_tax_pct = max(0.0, min(20.0, float(profile.get("local_tax_pct") or 0.0)))

    # Pre-tax deductions (annualized)
    # 401(k) capped at 2026 elective deferral limit (~$24,500)
    annual_401k = min(gross_annual * (retirement_pct / 100.0), 24500.0)
    annual_sec125 = (health_per_paycheck + hsa_per_paycheck + other_pretax_per_paycheck) * periods
    annual_pretax_total = min(gross_annual, annual_401k + annual_sec125)
    annual_posttax_total = posttax_per_paycheck * periods

    # Income-taxable wages (after 401k + Section 125 deductions)
    income_tax_wages = max(0.0, gross_annual - annual_pretax_total)
    # FICA wages (Section 125 reduces FICA, 401k does NOT)
    fica_wages = max(0.0, gross_annual - min(gross_annual, annual_sec125))

    # Federal Income Tax
    fed_std_ded = FEDERAL_STD_DEDUCTION_2026[filing_status]
    fed_taxable = max(0.0, income_tax_wages - fed_std_ded)
    fed_tax_annual, fed_marginal = _apply_brackets(fed_taxable, FEDERAL_BRACKETS_2026[filing_status])

    # FICA
    ss_annual = min(fica_wages, SS_WAGE_BASE_2026) * SS_RATE
    addl_medicare_thresh = 250000.0 if filing_status == "married_joint" else 200000.0
    medicare_annual = fica_wages * MEDICARE_RATE + max(0.0, fica_wages - addl_medicare_thresh) * ADDL_MEDICARE_RATE
    fica_annual = ss_annual + medicare_annual

    # State & Local Taxes
    state_tax_annual, state_sdi_annual, state_marginal = calculate_state_tax(
        state, income_tax_wages, gross_annual, filing_status
    )
    local_tax_annual = income_tax_wages * (local_tax_pct / 100.0)

    total_taxes_annual = fed_tax_annual + fica_annual + state_tax_annual + state_sdi_annual + local_tax_annual
    net_annual = max(0.0, gross_annual - annual_pretax_total - total_taxes_annual - annual_posttax_total)

    net_per_paycheck = net_annual / periods if periods else 0.0
    gross_per_paycheck = gross_annual / periods if periods else 0.0
    monthly_net_avg = net_annual / 12.0
    monthly_gross_avg = gross_annual / 12.0

    # Conservative monthly net for budgeting:
    # For biweekly (26 checks/yr), budgeting on 2 checks/month prevents cash-flow crunches
    # and creates 2 extra "bonus" paychecks/year for debt payoff.
    if pay_frequency == "biweekly":
        monthly_net_budget_base = net_per_paycheck * 2.0
        extra_paychecks_annual = net_per_paycheck * 2.0
    elif pay_frequency == "weekly":
        monthly_net_budget_base = net_per_paycheck * 4.0
        extra_paychecks_annual = net_per_paycheck * 4.0
    else:
        monthly_net_budget_base = monthly_net_avg
        extra_paychecks_annual = 0.0

    effective_tax_rate = (total_taxes_annual / gross_annual * 100.0) if gross_annual > 0 else 0.0
    take_home_pct = (net_annual / gross_annual * 100.0) if gross_annual > 0 else 0.0

    return {
        "pay_type": pay_type,
        "pay_frequency": pay_frequency,
        "periods_per_year": periods,
        "state": state,
        "filing_status": filing_status,
        "gross_annual": round(gross_annual, 2),
        "gross_per_paycheck": round(gross_per_paycheck, 2),
        "monthly_gross_avg": round(monthly_gross_avg, 2),
        "net_annual": round(net_annual, 2),
        "net_per_paycheck": round(net_per_paycheck, 2),
        "monthly_net_avg": round(monthly_net_avg, 2),
        "monthly_net_budget_base": round(monthly_net_budget_base, 2),
        "extra_paychecks_annual": round(extra_paychecks_annual, 2),
        "effective_tax_rate_pct": round(effective_tax_rate, 2),
        "take_home_pct": round(take_home_pct, 2),
        "federal_marginal_pct": round(fed_marginal * 100.0, 2),
        "state_marginal_pct": round(state_marginal * 100.0, 2),
        "breakdown_per_paycheck": {
            "gross": round(gross_per_paycheck, 2),
            "pretax_401k": round(annual_401k / periods, 2),
            "pretax_benefits": round(annual_sec125 / periods, 2),
            "federal_tax": round(fed_tax_annual / periods, 2),
            "social_security": round(ss_annual / periods, 2),
            "medicare": round(medicare_annual / periods, 2),
            "state_tax": round(state_tax_annual / periods, 2),
            "state_sdi": round(state_sdi_annual / periods, 2),
            "local_tax": round(local_tax_annual / periods, 2),
            "posttax_deductions": round(posttax_per_paycheck, 2),
            "net_take_home": round(net_per_paycheck, 2),
        },
        "breakdown_annual": {
            "gross": round(gross_annual, 2),
            "pretax_total": round(annual_pretax_total, 2),
            "federal_tax": round(fed_tax_annual, 2),
            "fica_tax": round(fica_annual, 2),
            "state_tax": round(state_tax_annual + state_sdi_annual, 2),
            "local_tax": round(local_tax_annual, 2),
            "total_taxes": round(total_taxes_annual, 2),
            "posttax_total": round(annual_posttax_total, 2),
            "net_take_home": round(net_annual, 2),
        },
    }


# ---------------------------------------------------------------------------
# Debt Payoff Engine (Avalanche vs Snowball vs Minimums Only)
# ---------------------------------------------------------------------------
def _add_months(start: date, months: int) -> str:
    year = start.year + (start.month - 1 + months) // 12
    month = (start.month - 1 + months) % 12 + 1
    return f"{year:04d}-{month:02d}"


def simulate_debt_strategy(
    debts: List[Dict[str, Any]],
    extra_monthly: float = 0.0,
    strategy: str = "avalanche",
    max_months: int = 360,
    start_date: Optional[date] = None,
) -> Dict[str, Any]:
    """Run month-by-month debt payoff amortization."""
    today = start_date or date.today()
    active = []
    for d in debts:
        bal = max(0.0, float(d.get("balance") or 0.0))
        if bal > 0.01:
            active.append(
                {
                    "id": d.get("id"),
                    "name": d.get("name", "Debt"),
                    "balance": bal,
                    "initial_balance": bal,
                    "apr": max(0.0, float(d.get("apr") or 0.0)),
                    "min_payment": max(0.0, float(d.get("min_payment") or 0.0)),
                    "paid_off_month": None,
                    "interest_paid": 0.0,
                }
            )

    total_initial_debt = sum(d["balance"] for d in active)
    total_minimums = sum(d["min_payment"] for d in active)

    if not active:
        return {
            "strategy": strategy,
            "extra_monthly": round(extra_monthly, 2),
            "total_initial_debt": 0.0,
            "total_minimums": 0.0,
            "months": 0,
            "payoff_date": _add_months(today, 0),
            "total_interest": 0.0,
            "total_paid": 0.0,
            "debt_free": True,
            "warnings": [],
            "payoff_order": [],
            "timeline": [{"month": 0, "label": _add_months(today, 0), "balance": 0.0}],
        }

    warnings: List[str] = []
    for d in active:
        first_month_interest = d["balance"] * (d["apr"] / 100.0 / 12.0)
        if d["min_payment"] <= first_month_interest and extra_monthly <= 0:
            warnings.append(
                f"{d['name']} minimum (${d['min_payment']:.0f}/mo) does not cover monthly interest (${first_month_interest:.2f}/mo)."
            )

    extra_budget = 0.0 if strategy == "minimums_only" else max(0.0, float(extra_monthly))
    total_interest = 0.0
    total_paid = 0.0
    timeline = [{"month": 0, "label": _add_months(today, 0), "balance": round(total_initial_debt, 2)}]
    payoff_order: List[Dict[str, Any]] = []

    month = 0
    while month < max_months and any(d["balance"] > 0.01 for d in active):
        month += 1
        # 1. Accrue monthly interest
        for d in active:
            if d["balance"] > 0.01:
                interest = d["balance"] * (d["apr"] / 100.0 / 12.0)
                d["balance"] += interest
                d["interest_paid"] += interest
                total_interest += interest

        # 2. Pay minimum payments; rollover freed minimums in avalanche/snowball
        rollover_pool = extra_budget
        for d in active:
            if d["balance"] <= 0.01:
                if strategy != "minimums_only":
                    rollover_pool += d["min_payment"]
                continue
            payment = min(d["balance"], d["min_payment"])
            d["balance"] -= payment
            total_paid += payment
            if strategy != "minimums_only" and payment < d["min_payment"]:
                rollover_pool += d["min_payment"] - payment
            if d["balance"] <= 0.01:
                d["balance"] = 0.0
                if d["paid_off_month"] is None:
                    d["paid_off_month"] = month
                    payoff_order.append(
                        {
                            "id": d["id"],
                            "name": d["name"],
                            "apr": d["apr"],
                            "initial_balance": round(d["initial_balance"], 2),
                            "paid_off_month": month,
                            "paid_off_date": _add_months(today, month),
                            "interest_paid": round(d["interest_paid"], 2),
                        }
                    )

        # 3. Direct rollover + extra budget to priority target(s)
        if strategy != "minimums_only" and rollover_pool > 0.01:
            remaining = [d for d in active if d["balance"] > 0.01]
            if strategy == "snowball":
                remaining.sort(key=lambda x: (x["balance"], -x["apr"]))
            else:  # avalanche
                remaining.sort(key=lambda x: (-x["apr"], x["balance"]))

            for d in remaining:
                if rollover_pool <= 0.01:
                    break
                extra_pay = min(d["balance"], rollover_pool)
                d["balance"] -= extra_pay
                rollover_pool -= extra_pay
                total_paid += extra_pay
                if d["balance"] <= 0.01:
                    d["balance"] = 0.0
                    if d["paid_off_month"] is None:
                        d["paid_off_month"] = month
                        payoff_order.append(
                            {
                                "id": d["id"],
                                "name": d["name"],
                                "apr": d["apr"],
                                "initial_balance": round(d["initial_balance"], 2),
                                "paid_off_month": month,
                                "paid_off_date": _add_months(today, month),
                                "interest_paid": round(d["interest_paid"], 2),
                            }
                        )

        remaining_total = sum(d["balance"] for d in active)
        timeline.append(
            {
                "month": month,
                "label": _add_months(today, month),
                "balance": round(remaining_total, 2),
            }
        )

    remaining_end = sum(d["balance"] for d in active)
    debt_free = remaining_end <= 0.01
    if not debt_free:
        warnings.append(
            f"Not fully paid off within {max_months // 12} years under this plan (${remaining_end:,.0f} remaining)."
        )

    # Downsample long timelines smoothly for clean UI charts (keep first, last, max ~60 pts)
    if len(timeline) > 65:
        step = max(1, len(timeline) // 60)
        sampled = timeline[::step]
        if sampled[-1]["month"] != timeline[-1]["month"]:
            sampled.append(timeline[-1])
        timeline_chart = sampled
    else:
        timeline_chart = timeline

    return {
        "strategy": strategy,
        "extra_monthly": round(extra_monthly, 2),
        "total_initial_debt": round(total_initial_debt, 2),
        "total_minimums": round(total_minimums, 2),
        "months": month,
        "years": round(month / 12.0, 1),
        "payoff_date": _add_months(today, month) if debt_free else f">{max_months // 12} yrs",
        "total_interest": round(total_interest, 2),
        "total_paid": round(total_paid, 2),
        "remaining_balance": round(remaining_end, 2),
        "debt_free": debt_free,
        "warnings": warnings,
        "payoff_order": payoff_order,
        "timeline": timeline_chart,
    }


def compare_debt_strategies(
    debts: List[Dict[str, Any]], extra_monthly: float = 0.0
) -> Dict[str, Any]:
    """Compare Minimums Only, Avalanche, and Snowball side by side."""
    minimums = simulate_debt_strategy(debts, extra_monthly=0.0, strategy="minimums_only")
    avalanche = simulate_debt_strategy(debts, extra_monthly=extra_monthly, strategy="avalanche")
    snowball = simulate_debt_strategy(debts, extra_monthly=extra_monthly, strategy="snowball")

    interest_saved_avalanche = max(0.0, round(minimums["total_interest"] - avalanche["total_interest"], 2))
    months_saved_avalanche = max(0, minimums["months"] - avalanche["months"])
    avalanche_vs_snowball_interest = round(snowball["total_interest"] - avalanche["total_interest"], 2)

    weighted_apr = 0.0
    total_bal = sum(max(0.0, float(d.get("balance") or 0.0)) for d in debts)
    if total_bal > 0:
        weighted_apr = sum(
            max(0.0, float(d.get("balance") or 0.0)) * max(0.0, float(d.get("apr") or 0.0))
            for d in debts
        ) / total_bal

    monthly_interest_burn = sum(
        max(0.0, float(d.get("balance") or 0.0)) * max(0.0, float(d.get("apr") or 0.0)) / 100.0 / 12.0
        for d in debts
    )

    return {
        "total_debt": round(total_bal, 2),
        "total_minimums": round(sum(max(0.0, float(d.get("min_payment") or 0.0)) for d in debts), 2),
        "weighted_apr_pct": round(weighted_apr, 2),
        "monthly_interest_burn": round(monthly_interest_burn, 2),
        "extra_monthly": round(extra_monthly, 2),
        "minimums_only": minimums,
        "avalanche": avalanche,
        "snowball": snowball,
        "highlights": {
            "interest_saved_vs_minimums": interest_saved_avalanche,
            "months_saved_vs_minimums": months_saved_avalanche,
            "avalanche_saves_over_snowball": max(0.0, avalanche_vs_snowball_interest),
            "recommended_strategy": "avalanche" if avalanche_vs_snowball_interest >= 100 else "snowball",
        },
    }


# ---------------------------------------------------------------------------
# Rent Affordability & Debt-Aware Cash-Flow Simulator
# ---------------------------------------------------------------------------
def calculate_rent_affordability(
    paycheck: Dict[str, Any],
    debts: List[Dict[str, Any]],
    candidate_rent: float,
    utilities_monthly: float = 180.0,
    non_rent_essentials: float = 750.0,
    discretionary_budget: float = 350.0,
    emergency_buffer_pct: float = 10.0,
) -> Dict[str, Any]:
    """Calculate debt-adjusted rent tiers and simulate a specific candidate rent."""
    monthly_net = float(paycheck.get("monthly_net_budget_base") or 0.0)
    monthly_net_avg = float(paycheck.get("monthly_net_avg") or monthly_net)
    monthly_gross = float(paycheck.get("monthly_gross_avg") or 0.0)
    debt_minimums = sum(max(0.0, float(d.get("min_payment") or 0.0)) for d in debts)
    total_debt = sum(max(0.0, float(d.get("balance") or 0.0)) for d in debts)

    utilities = max(0.0, float(utilities_monthly))
    essentials = max(0.0, float(non_rent_essentials))
    discretionary = max(0.0, float(discretionary_budget))
    emergency_buffer = monthly_net * (max(0.0, float(emergency_buffer_pct)) / 100.0)

    # Classic rule of thumb (often too high when carrying debt)
    classic_30_gross = max(0.0, monthly_gross * 0.30 - utilities)

    # True cash-flow ceiling before going negative
    max_all_in_housing = max(0.0, monthly_net - debt_minimums - essentials - discretionary - (monthly_net * 0.05))
    hard_ceiling_rent = max(0.0, max_all_in_housing - utilities)

    # Balanced safe tier: preserves emergency cushion + solid debt payoff momentum
    debt_payoff_target_balanced = min(monthly_net * 0.15, max(250.0, total_debt * 0.02)) if total_debt > 0 else 0.0
    balanced_all_in = max(
        0.0,
        monthly_net - debt_minimums - essentials - discretionary - emergency_buffer - debt_payoff_target_balanced,
    )
    balanced_rent = max(0.0, min(balanced_all_in - utilities, monthly_net * 0.30 - utilities))

    # Aggressive "Debt-Crusher" tier: targets ~22% of net or maximizes extra debt payoff
    debt_payoff_target_agg = min(monthly_net * 0.25, max(500.0, total_debt * 0.035)) if total_debt > 0 else 0.0
    aggressive_all_in = max(
        0.0,
        monthly_net - debt_minimums - essentials - (discretionary * 0.8) - emergency_buffer - debt_payoff_target_agg,
    )
    aggressive_rent = max(0.0, min(aggressive_all_in - utilities, monthly_net * 0.24 - utilities))

    # Ensure monotonic ordering aggressive <= balanced <= hard_ceiling
    balanced_rent = min(balanced_rent, hard_ceiling_rent)
    aggressive_rent = min(aggressive_rent, balanced_rent)

    # Evaluate the user's candidate rent
    cand_rent = max(0.0, float(candidate_rent))
    all_in_housing = cand_rent + utilities
    fixed_plus_living = all_in_housing + debt_minimums + essentials + discretionary
    monthly_surplus = monthly_net - fixed_plus_living
    extra_for_debt = max(0.0, monthly_surplus - (monthly_net * 0.05))  # keep 5% cash buffer
    pct_of_net = (all_in_housing / monthly_net * 100.0) if monthly_net > 0 else 0.0
    pct_of_gross = (all_in_housing / monthly_gross * 100.0) if monthly_gross > 0 else 0.0

    if monthly_net <= 0:
        verdict = "enter_income"
        verdict_label = "Enter Income First"
        verdict_note = "Add your paycheck details to calculate rent affordability."
    elif monthly_surplus < 0:
        verdict = "danger"
        verdict_label = "Unsustainable — Cash-Flow Deficit"
        verdict_note = f"This rent puts you ${abs(monthly_surplus):,.0f}/mo underwater before extra debt payoff. Look for roommates, a studio, or lower-cost area."
    elif cand_rent > hard_ceiling_rent:
        verdict = "tight"
        verdict_label = "Too Tight — Zero Safety Margin"
        verdict_note = "Barely covers minimums with almost no room for emergencies or extra debt payments."
    elif cand_rent > balanced_rent:
        verdict = "caution"
        verdict_label = "Manageable, But Slows Debt Payoff"
        verdict_note = f"Affordable, though dropping rent closer to ${balanced_rent:,.0f}/mo would meaningfully accelerate your debt-free date."
    elif cand_rent <= aggressive_rent:
        verdict = "crusher"
        verdict_label = "Debt-Crusher Sweet Spot"
        verdict_note = f"Leaves roughly ${extra_for_debt:,.0f}/mo to aggressively wipe out debt while keeping a safety cushion."
    else:
        verdict = "healthy"
        verdict_label = "Balanced & Safe"
        verdict_note = f"Covers essentials, buffer, and frees about ${extra_for_debt:,.0f}/mo for extra debt payoff."

    # Simulate debt-free impact at this candidate rent vs balanced rent
    cand_debt_sim = simulate_debt_strategy(debts, extra_monthly=extra_for_debt, strategy="avalanche")
    agg_extra = max(0.0, monthly_net - (aggressive_rent + utilities + debt_minimums + essentials + discretionary) - (monthly_net * 0.05))
    agg_debt_sim = simulate_debt_strategy(debts, extra_monthly=agg_extra, strategy="avalanche")

    return {
        "monthly_net_base": round(monthly_net, 2),
        "monthly_net_avg": round(monthly_net_avg, 2),
        "monthly_gross": round(monthly_gross, 2),
        "debt_minimums": round(debt_minimums, 2),
        "essentials": round(essentials, 2),
        "discretionary": round(discretionary, 2),
        "utilities": round(utilities, 2),
        "tiers": {
            "debt_crusher_rent": round(aggressive_rent, 0),
            "balanced_rent": round(balanced_rent, 0),
            "hard_ceiling_rent": round(hard_ceiling_rent, 0),
            "classic_30_gross_rent": round(classic_30_gross, 0),
        },
        "candidate": {
            "rent": round(cand_rent, 2),
            "all_in_housing": round(all_in_housing, 2),
            "pct_of_net": round(pct_of_net, 1),
            "pct_of_gross": round(pct_of_gross, 1),
            "monthly_surplus": round(monthly_surplus, 2),
            "extra_for_debt": round(extra_for_debt, 2),
            "verdict": verdict,
            "verdict_label": verdict_label,
            "verdict_note": verdict_note,
            "debt_free_date": cand_debt_sim["payoff_date"],
            "debt_free_months": cand_debt_sim["months"],
            "debt_total_interest": cand_debt_sim["total_interest"],
        },
        "comparison_debt_crusher": {
            "rent": round(aggressive_rent, 0),
            "extra_for_debt": round(agg_extra, 2),
            "debt_free_months": agg_debt_sim["months"],
            "debt_free_date": agg_debt_sim["payoff_date"],
            "months_faster": max(0, cand_debt_sim["months"] - agg_debt_sim["months"]),
            "interest_saved": max(0.0, round(cand_debt_sim["total_interest"] - agg_debt_sim["total_interest"], 2)),
        },
    }
