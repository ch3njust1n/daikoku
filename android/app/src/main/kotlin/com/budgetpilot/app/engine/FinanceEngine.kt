package com.budgetpilot.app.engine

import com.budgetpilot.app.data.DebtAccount
import com.budgetpilot.app.data.DebtComparisonResult
import com.budgetpilot.app.data.DebtPayoffMilestone
import com.budgetpilot.app.data.DebtSimulationResult
import com.budgetpilot.app.data.FinancialGoal
import com.budgetpilot.app.data.PaycheckResult
import com.budgetpilot.app.data.RentAffordabilityResult
import com.budgetpilot.app.data.TimelinePoint
import com.budgetpilot.app.data.UserProfile
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round

object FinanceEngine {

    private data class Bracket(val upper: Double, val rate: Double)
    private data class ProgressiveState(
        val stdDeduction: Double,
        val brackets: List<Bracket>,
        val sdiRate: Double = 0.0,
        val exemptionCredit: Double = 0.0,
    )

    private val federalStdDeduction = mapOf(
        "single" to 16100.0,
        "married_joint" to 32200.0,
        "married_separate" to 16100.0,
        "head_of_household" to 24150.0,
    )

    private val federalBrackets = mapOf(
        "single" to listOf(
            Bracket(12400.0, 0.10), Bracket(50400.0, 0.12), Bracket(105700.0, 0.22),
            Bracket(201775.0, 0.24), Bracket(256225.0, 0.32), Bracket(640600.0, 0.35),
            Bracket(Double.POSITIVE_INFINITY, 0.37),
        ),
        "married_joint" to listOf(
            Bracket(24800.0, 0.10), Bracket(100800.0, 0.12), Bracket(211400.0, 0.22),
            Bracket(403550.0, 0.24), Bracket(512450.0, 0.32), Bracket(768700.0, 0.35),
            Bracket(Double.POSITIVE_INFINITY, 0.37),
        ),
        "married_separate" to listOf(
            Bracket(12400.0, 0.10), Bracket(50400.0, 0.12), Bracket(105700.0, 0.22),
            Bracket(201775.0, 0.24), Bracket(256225.0, 0.32), Bracket(384350.0, 0.35),
            Bracket(Double.POSITIVE_INFINITY, 0.37),
        ),
        "head_of_household" to listOf(
            Bracket(17700.0, 0.10), Bracket(67450.0, 0.12), Bracket(105700.0, 0.22),
            Bracket(201750.0, 0.24), Bracket(256200.0, 0.32), Bracket(640600.0, 0.35),
            Bracket(Double.POSITIVE_INFINITY, 0.37),
        ),
    )

    private val noTaxStates = setOf("AK", "FL", "NH", "NV", "SD", "TN", "TX", "WA", "WY")

    private val flatTaxStates = mapOf(
        "AZ" to (0.025 to 14600.0), "CO" to (0.044 to 15000.0), "GA" to (0.0519 to 12000.0),
        "IA" to (0.038 to 0.0), "ID" to (0.053 to 14600.0), "IL" to (0.0495 to 2775.0),
        "IN" to (0.0295 to 1000.0), "KY" to (0.035 to 3270.0), "LA" to (0.030 to 12500.0),
        "MA" to (0.050 to 4400.0), "MI" to (0.0425 to 5600.0), "MS" to (0.040 to 10000.0),
        "NC" to (0.0399 to 12750.0), "PA" to (0.0307 to 0.0), "UT" to (0.045 to 0.0),
    )

    private val progressiveStates = mapOf(
        "CA" to ProgressiveState(
            stdDeduction = 5706.0,
            sdiRate = 0.013,
            exemptionCredit = 153.0,
            brackets = listOf(
                Bracket(10756.0, 0.01), Bracket(25499.0, 0.02), Bracket(40245.0, 0.04),
                Bracket(55866.0, 0.06), Bracket(70606.0, 0.08), Bracket(360659.0, 0.093),
                Bracket(432787.0, 0.103), Bracket(721314.0, 0.113), Bracket(1000000.0, 0.123),
                Bracket(Double.POSITIVE_INFINITY, 0.133),
            ),
        ),
        "NY" to ProgressiveState(
            stdDeduction = 8000.0,
            brackets = listOf(
                Bracket(8500.0, 0.04), Bracket(11700.0, 0.045), Bracket(13900.0, 0.0525),
                Bracket(80650.0, 0.055), Bracket(215400.0, 0.06), Bracket(1077550.0, 0.0685),
                Bracket(5000000.0, 0.0965), Bracket(Double.POSITIVE_INFINITY, 0.103),
            ),
        ),
        "NJ" to ProgressiveState(
            stdDeduction = 1000.0,
            brackets = listOf(
                Bracket(20000.0, 0.014), Bracket(35000.0, 0.0175), Bracket(40000.0, 0.035),
                Bracket(75000.0, 0.05525), Bracket(500000.0, 0.0637), Bracket(1000000.0, 0.0897),
                Bracket(Double.POSITIVE_INFINITY, 0.1075),
            ),
        ),
        "OR" to ProgressiveState(
            stdDeduction = 2800.0,
            brackets = listOf(
                Bracket(4400.0, 0.0475), Bracket(11050.0, 0.0675),
                Bracket(125000.0, 0.0875), Bracket(Double.POSITIVE_INFINITY, 0.099),
            ),
        ),
        "VA" to ProgressiveState(
            stdDeduction = 8500.0,
            brackets = listOf(
                Bracket(3000.0, 0.02), Bracket(5000.0, 0.03),
                Bracket(17000.0, 0.05), Bracket(Double.POSITIVE_INFINITY, 0.0575),
            ),
        ),
        "MD" to ProgressiveState(
            stdDeduction = 2700.0,
            brackets = listOf(
                Bracket(1000.0, 0.02), Bracket(2000.0, 0.03), Bracket(3000.0, 0.04),
                Bracket(100000.0, 0.0475), Bracket(125000.0, 0.05), Bracket(150000.0, 0.0525),
                Bracket(250000.0, 0.055), Bracket(Double.POSITIVE_INFINITY, 0.0575),
            ),
        ),
        "MN" to ProgressiveState(
            stdDeduction = 14950.0,
            brackets = listOf(
                Bracket(32570.0, 0.0535), Bracket(106990.0, 0.068),
                Bracket(198630.0, 0.0785), Bracket(Double.POSITIVE_INFINITY, 0.0985),
            ),
        ),
        "WI" to ProgressiveState(
            stdDeduction = 13560.0,
            brackets = listOf(
                Bracket(14680.0, 0.035), Bracket(29370.0, 0.044),
                Bracket(323290.0, 0.053), Bracket(Double.POSITIVE_INFINITY, 0.0765),
            ),
        ),
        "OH" to ProgressiveState(
            stdDeduction = 2400.0,
            brackets = listOf(
                Bracket(26050.0, 0.0), Bracket(100000.0, 0.0275),
                Bracket(Double.POSITIVE_INFINITY, 0.035),
            ),
        ),
        "CT" to ProgressiveState(
            stdDeduction = 0.0,
            brackets = listOf(
                Bracket(10000.0, 0.02), Bracket(50000.0, 0.045), Bracket(100000.0, 0.055),
                Bracket(200000.0, 0.06), Bracket(250000.0, 0.065), Bracket(500000.0, 0.069),
                Bracket(Double.POSITIVE_INFINITY, 0.0699),
            ),
        ),
        "DC" to ProgressiveState(
            stdDeduction = 14600.0,
            brackets = listOf(
                Bracket(10000.0, 0.04), Bracket(40000.0, 0.06), Bracket(60000.0, 0.065),
                Bracket(250000.0, 0.085), Bracket(500000.0, 0.0925), Bracket(1000000.0, 0.0975),
                Bracket(Double.POSITIVE_INFINITY, 0.1075),
            ),
        ),
    )

    val allStates: List<String> = listOf(
        "AL", "AK", "AZ", "AR", "CA", "CO", "CT", "DC", "DE", "FL", "GA", "HI", "ID", "IL",
        "IN", "IA", "KS", "KY", "LA", "ME", "MD", "MA", "MI", "MN", "MS", "MO", "MT", "NE",
        "NV", "NH", "NJ", "NM", "NY", "NC", "ND", "OH", "OK", "OR", "PA", "RI", "SC", "SD",
        "TN", "TX", "UT", "VT", "VA", "WA", "WV", "WI", "WY",
    )

    private fun round2(v: Double): Double = round(v * 100.0) / 100.0

    private fun applyBrackets(taxable: Double, brackets: List<Bracket>): Pair<Double, Double> {
        if (taxable <= 0.0) return 0.0 to (brackets.firstOrNull()?.rate ?: 0.0)
        var tax = 0.0
        var prev = 0.0
        var marginal = brackets.first().rate
        for (b in brackets) {
            if (taxable <= prev) break
            val chunk = min(taxable, b.upper) - prev
            if (chunk > 0.0) {
                tax += chunk * b.rate
                marginal = b.rate
            }
            prev = b.upper
        }
        return tax to marginal
    }

    private fun calculateStateTax(
        stateCode: String,
        stateTaxableGross: Double,
        grossAnnual: Double,
        filingStatus: String,
    ): Triple<Double, Double, Double> {
        val st = stateCode.uppercase().trim()
        val mult = if (filingStatus == "married_joint") 2.0 else 1.0
        if (st in noTaxStates) return Triple(0.0, 0.0, 0.0)
        flatTaxStates[st]?.let { (rate, stdDed) ->
            val taxable = max(0.0, stateTaxableGross - stdDed * mult)
            return Triple(taxable * rate, 0.0, rate)
        }
        val prog = progressiveStates[st]
        if (prog == null) {
            val taxable = max(0.0, stateTaxableGross - 10000.0 * mult)
            return Triple(taxable * 0.045, 0.0, 0.045)
        }
        val taxable = max(0.0, stateTaxableGross - prog.stdDeduction * mult)
        val scaled = prog.brackets.map {
            Bracket(if (it.upper.isInfinite()) Double.POSITIVE_INFINITY else it.upper * mult, it.rate)
        }
        val (rawTax, marginal) = applyBrackets(taxable, scaled)
        val tax = max(0.0, rawTax - prog.exemptionCredit * mult)
        val sdi = grossAnnual * prog.sdiRate
        return Triple(tax, sdi, marginal)
    }

    fun calculatePaycheck(profile: UserProfile): PaycheckResult {
        val grossAnnual = if (profile.payType == "hourly") {
            max(0.0, profile.hourlyRate) * max(0.0, profile.hoursPerWeek) * 52.0
        } else {
            max(0.0, profile.grossAnnual)
        }
        val periods = when (profile.payFrequency) {
            "weekly" -> 52
            "biweekly" -> 26
            "semimonthly" -> 24
            "monthly" -> 12
            else -> 26
        }
        val filing = if (profile.filingStatus in federalBrackets) profile.filingStatus else "single"
        val annual401k = min(grossAnnual * (profile.retirement401kPct.coerceIn(0.0, 100.0) / 100.0), 24500.0)
        val annualSec125 = (max(0.0, profile.healthPerPaycheck) + max(0.0, profile.hsaPerPaycheck)) * periods
        val annualPretax = min(grossAnnual, annual401k + annualSec125)
        val annualPosttax = max(0.0, profile.posttaxPerPaycheck) * periods

        val incomeTaxWages = max(0.0, grossAnnual - annualPretax)
        val ficaWages = max(0.0, grossAnnual - min(grossAnnual, annualSec125))

        val fedTaxable = max(0.0, incomeTaxWages - (federalStdDeduction[filing] ?: 16100.0))
        val (fedTaxAnnual, fedMarginal) = applyBrackets(fedTaxable, federalBrackets.getValue(filing))

        val ssAnnual = min(ficaWages, 184500.0) * 0.062
        val addlMedThresh = if (filing == "married_joint") 250000.0 else 200000.0
        val medAnnual = ficaWages * 0.0145 + max(0.0, ficaWages - addlMedThresh) * 0.009

        val (stateTaxAnnual, stateSdiAnnual, stateMarginal) = calculateStateTax(
            profile.state, incomeTaxWages, grossAnnual, filing
        )
        val localTaxAnnual = incomeTaxWages * (profile.localTaxPct.coerceIn(0.0, 20.0) / 100.0)

        val totalTaxes = fedTaxAnnual + ssAnnual + medAnnual + stateTaxAnnual + stateSdiAnnual + localTaxAnnual
        val netAnnual = max(0.0, grossAnnual - annualPretax - totalTaxes - annualPosttax)

        val netPerCheck = netAnnual / periods
        val grossPerCheck = grossAnnual / periods
        val monthlyNetAvg = netAnnual / 12.0
        val (monthlyBase, extraAnnual) = when (profile.payFrequency) {
            "biweekly" -> (netPerCheck * 2.0) to (netPerCheck * 2.0)
            "weekly" -> (netPerCheck * 4.0) to (netPerCheck * 4.0)
            else -> monthlyNetAvg to 0.0
        }

        val effTaxPct = if (grossAnnual > 0.0) (totalTaxes / grossAnnual * 100.0) else 0.0
        val takeHomePct = if (grossAnnual > 0.0) (netAnnual / grossAnnual * 100.0) else 0.0

        return PaycheckResult(
            grossAnnual = round2(grossAnnual),
            grossPerPaycheck = round2(grossPerCheck),
            netAnnual = round2(netAnnual),
            netPerPaycheck = round2(netPerCheck),
            monthlyNetAvg = round2(monthlyNetAvg),
            monthlyNetBudgetBase = round2(monthlyBase),
            extraPaychecksAnnual = round2(extraAnnual),
            effectiveTaxRatePct = round2(effTaxPct),
            takeHomePct = round2(takeHomePct),
            federalMarginalPct = round2(fedMarginal * 100.0),
            stateMarginalPct = round2(stateMarginal * 100.0),
            periodsPerYear = periods,
            federalPerCheck = round2(fedTaxAnnual / periods),
            statePerCheck = round2(stateTaxAnnual / periods),
            stateSdiPerCheck = round2(stateSdiAnnual / periods),
            localPerCheck = round2(localTaxAnnual / periods),
            socialSecurityPerCheck = round2(ssAnnual / periods),
            medicarePerCheck = round2(medAnnual / periods),
            pretax401kPerCheck = round2(annual401k / periods),
            pretaxBenefitsPerCheck = round2(annualSec125 / periods),
            posttaxPerCheck = round2(profile.posttaxPerPaycheck),
        )
    }

    private fun addMonthsLabel(start: LocalDate, months: Int): String {
        val d = start.plusMonths(months.toLong())
        return "%04d-%02d".format(d.year, d.monthValue)
    }

    fun simulateDebtStrategy(
        debts: List<DebtAccount>,
        extraMonthly: Double,
        strategy: String = "avalanche",
        maxMonths: Int = 360,
        startDate: LocalDate = LocalDate.now(),
    ): DebtSimulationResult {
        data class MutableDebt(
            val name: String,
            var balance: Double,
            val initialBalance: Double,
            val apr: Double,
            val minPayment: Double,
            var paidOffMonth: Int? = null,
            var interestPaid: Double = 0.0,
        )

        val active = debts.filter { it.balance > 0.01 }.map {
            MutableDebt(it.name, it.balance, it.balance, max(0.0, it.apr), max(0.0, it.minPayment))
        }
        val initialTotal = active.sumOf { it.balance }
        val totalMins = active.sumOf { it.minPayment }

        if (active.isEmpty()) {
            val lbl = addMonthsLabel(startDate, 0)
            return DebtSimulationResult(
                strategy = strategy,
                extraMonthly = round2(extraMonthly),
                totalInitialDebt = 0.0,
                totalMinimums = 0.0,
                months = 0,
                payoffDate = lbl,
                totalInterest = 0.0,
                debtFree = true,
                payoffOrder = emptyList(),
                timeline = listOf(TimelinePoint(0, lbl, 0.0)),
            )
        }

        val extraBudget = if (strategy == "minimums_only") 0.0 else max(0.0, extraMonthly)
        var totalInterest = 0.0
        val timeline = mutableListOf(TimelinePoint(0, addMonthsLabel(startDate, 0), round2(initialTotal)))
        val milestones = mutableListOf<DebtPayoffMilestone>()
        var month = 0

        while (month < maxMonths && active.any { it.balance > 0.01 }) {
            month++
            for (d in active) {
                if (d.balance > 0.01) {
                    val interest = d.balance * (d.apr / 100.0 / 12.0)
                    d.balance += interest
                    d.interestPaid += interest
                    totalInterest += interest
                }
            }

            var pool = extraBudget
            for (d in active) {
                if (d.balance <= 0.01) {
                    if (strategy != "minimums_only") pool += d.minPayment
                    continue
                }
                val pay = min(d.balance, d.minPayment)
                d.balance -= pay
                if (strategy != "minimums_only" && pay < d.minPayment) {
                    pool += (d.minPayment - pay)
                }
                if (d.balance <= 0.01) {
                    d.balance = 0.0
                    if (d.paidOffMonth == null) {
                        d.paidOffMonth = month
                        milestones += DebtPayoffMilestone(
                            d.name, d.apr, round2(d.initialBalance), month, addMonthsLabel(startDate, month), round2(d.interestPaid)
                        )
                    }
                }
            }

            if (strategy != "minimums_only" && pool > 0.01) {
                val ordered = active.filter { it.balance > 0.01 }.let { list ->
                    if (strategy == "snowball") list.sortedWith(compareBy<MutableDebt> { it.balance }.thenByDescending { it.apr })
                    else list.sortedWith(compareByDescending<MutableDebt> { it.apr }.thenBy { it.balance })
                }
                for (d in ordered) {
                    if (pool <= 0.01) break
                    val pay = min(d.balance, pool)
                    d.balance -= pay
                    pool -= pay
                    if (d.balance <= 0.01) {
                        d.balance = 0.0
                        if (d.paidOffMonth == null) {
                            d.paidOffMonth = month
                            milestones += DebtPayoffMilestone(
                                d.name, d.apr, round2(d.initialBalance), month, addMonthsLabel(startDate, month), round2(d.interestPaid)
                            )
                        }
                    }
                }
            }

            timeline += TimelinePoint(month, addMonthsLabel(startDate, month), round2(active.sumOf { it.balance }))
        }

        val debtFree = active.sumOf { it.balance } <= 0.01
        val sampled = if (timeline.size > 60) {
            val step = max(1, timeline.size / 55)
            timeline.filterIndexed { idx, _ -> idx % step == 0 || idx == timeline.lastIndex }
        } else timeline

        return DebtSimulationResult(
            strategy = strategy,
            extraMonthly = round2(extraMonthly),
            totalInitialDebt = round2(initialTotal),
            totalMinimums = round2(totalMins),
            months = month,
            payoffDate = if (debtFree) addMonthsLabel(startDate, month) else ">${maxMonths / 12} yrs",
            totalInterest = round2(totalInterest),
            debtFree = debtFree,
            payoffOrder = milestones,
            timeline = sampled,
        )
    }

    fun enrichGoals(
        goals: List<FinancialGoal>,
        annualInflationPct: Double = 3.0,
        asOf: LocalDate = LocalDate.now(),
    ): List<FinancialGoal> {
        val infl = max(0.0, annualInflationPct) / 100.0
        return goals.map { g ->
            val targetDt = try {
                LocalDate.parse(g.targetDate.take(10))
            } catch (_: Exception) {
                asOf.plusMonths(12)
            }
            val months = max(1L, ChronoUnit.MONTHS.between(asOf, targetDt)).toDouble()
            val years = months / 12.0
            val inflAdjTarget = round2(g.targetAmount * (1.0 + infl).pow(years))
            val remaining = max(0.0, inflAdjTarget - g.savedAmount)
            val monthlyReq = round2(remaining / months)
            g.copy(
                monthlyRequired = monthlyReq,
                inflationAdjustedTarget = inflAdjTarget,
            )
        }
    }

    fun compareDebtStrategies(
        debts: List<DebtAccount>,
        extraMonthly: Double,
        annualInflationPct: Double = 3.0,
        startDate: LocalDate = LocalDate.now(),
    ): DebtComparisonResult {
        val mins = simulateDebtStrategy(debts, 0.0, "minimums_only", startDate = startDate)
        val av = simulateDebtStrategy(debts, extraMonthly, "avalanche", startDate = startDate)
        val sn = simulateDebtStrategy(debts, extraMonthly, "snowball", startDate = startDate)

        val totalBal = debts.sumOf { max(0.0, it.balance) }
        val totalMin = debts.sumOf { max(0.0, it.minPayment) }
        val weightedApr = if (totalBal > 0.0) debts.sumOf { max(0.0, it.balance) * max(0.0, it.apr) } / totalBal else 0.0
        val infl = max(0.0, annualInflationPct) / 100.0
        // Fisher equation for real inflation-adjusted APR
        val realApr = if (weightedApr > 0.0) (((1.0 + weightedApr / 100.0) / (1.0 + infl)) - 1.0) * 100.0 else 0.0
        val moInterest = debts.sumOf { max(0.0, it.balance) * max(0.0, it.apr) / 100.0 / 12.0 }
        // Discount future interest back to today's purchasing-power dollars using midpoint duration
        val avgYears = (av.months / 24.0).coerceAtLeast(0.0)
        val pvInterest = av.totalInterest / (1.0 + infl).pow(avgYears)

        return DebtComparisonResult(
            totalDebt = round2(totalBal),
            totalMinimums = round2(totalMin),
            weightedAprPct = round2(weightedApr),
            realWeightedAprPct = round2(realApr),
            monthlyInterestBurn = round2(moInterest),
            extraMonthly = round2(extraMonthly),
            minimumsOnly = mins,
            avalanche = av,
            snowball = sn,
            interestSavedVsMinimums = round2(max(0.0, mins.totalInterest - av.totalInterest)),
            monthsSavedVsMinimums = max(0, mins.months - av.months),
            inflationAdjustedInterestAvalanche = round2(pvInterest),
        )
    }

    fun calculateRentAffordability(
        paycheck: PaycheckResult,
        debts: List<DebtAccount>,
        candidateRent: Double,
        utilitiesMonthly: Double,
        nonRentEssentials: Double,
        discretionaryBudget: Double,
        monthlyGoalConstraint: Double = 0.0,
        startDate: LocalDate = LocalDate.now(),
    ): RentAffordabilityResult {
        val netBase = paycheck.monthlyNetBudgetBase
        val grossAvg = paycheck.grossAnnual / 12.0
        val debtMins = debts.sumOf { max(0.0, it.minPayment) }
        val totalDebt = debts.sumOf { max(0.0, it.balance) }
        val utils = max(0.0, utilitiesMonthly)
        val essentials = max(0.0, nonRentEssentials) + max(0.0, monthlyGoalConstraint)
        val disc = max(0.0, discretionaryBudget)

        val classic30 = max(0.0, grossAvg * 0.30 - utils)
        val hardCeiling = max(0.0, netBase - debtMins - essentials - disc - netBase * 0.05 - utils)
        val balDebtTarget = if (totalDebt > 0.0) min(netBase * 0.18, max(300.0, totalDebt * 0.025)) else 0.0
        val balancedRaw = max(0.0, min(netBase - debtMins - essentials - disc - netBase * 0.08 - balDebtTarget - utils, netBase * 0.30 - utils))
        val aggDebtTarget = if (totalDebt > 0.0) min(netBase * 0.30, max(600.0, totalDebt * 0.04)) else 0.0
        val crusherRaw = max(0.0, min(netBase - debtMins - essentials - disc * 0.8 - netBase * 0.06 - aggDebtTarget - utils, netBase * 0.24 - utils))

        val balanced = min(balancedRaw, hardCeiling)
        val crusher = min(crusherRaw, balanced)

        val cand = max(0.0, candidateRent)
        val allIn = cand + utils
        val surplus = netBase - (allIn + debtMins + essentials + disc)
        val extraForDebt = max(0.0, surplus - netBase * 0.05)
        val pctNet = if (netBase > 0.0) (allIn / netBase * 100.0) else 0.0

        val (verdict, label, note) = when {
            netBase <= 0.0 -> Triple("caution", "Enter Income", "Save your paycheck info to calculate rent tiers.")
            surplus < 0.0 -> Triple("danger", "Cash-Flow Deficit", "Puts you $${round(kotlin.math.abs(surplus)).toInt()}/mo underwater before extra debt payoff.")
            cand > hardCeiling -> Triple("tight", "Too Tight — No Buffer", "Leaves almost zero room for surprises or aggressive debt payoff.")
            cand > balanced -> Triple("caution", "Manageable, Slower Payoff", "Dropping closer to $${round(balanced).toInt()}/mo accelerates debt freedom.")
            cand <= crusher -> Triple("crusher", "Debt-Crusher Sweet Spot", "Frees ~$${round(extraForDebt).toInt()}/mo to aggressively wipe out debt!")
            else -> Triple("healthy", "Balanced & Safe", "Covers essentials + frees ~$${round(extraForDebt).toInt()}/mo for extra debt payoff.")
        }

        val candSim = simulateDebtStrategy(debts, extraForDebt, "avalanche", startDate = startDate)
        val aggExtra = max(0.0, netBase - (crusher + utils + debtMins + essentials + disc) - netBase * 0.05)
        val aggSim = simulateDebtStrategy(debts, aggExtra, "avalanche", startDate = startDate)

        return RentAffordabilityResult(
            debtCrusherRent = round(crusher),
            balancedRent = round(balanced),
            hardCeilingRent = round(hardCeiling),
            classic30GrossRent = round(classic30),
            candidateRent = round2(cand),
            utilities = round2(utils),
            allInHousing = round2(allIn),
            pctOfNet = round2(pctNet),
            monthlySurplus = round2(surplus),
            extraForDebt = round2(extraForDebt),
            verdict = verdict,
            verdictLabel = label,
            verdictNote = note,
            debtFreeDate = candSim.payoffDate,
            debtFreeMonths = candSim.months,
            monthsFasterAtCrusher = max(0, candSim.months - aggSim.months),
            interestSavedAtCrusher = round2(max(0.0, candSim.totalInterest - aggSim.totalInterest)),
        )
    }
}
