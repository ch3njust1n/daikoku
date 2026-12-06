package com.budgetpilot.app.engine

import com.budgetpilot.app.data.CategoryBudget
import com.budgetpilot.app.data.CategoryForecast
import com.budgetpilot.app.data.DailySpendPoint
import com.budgetpilot.app.data.DebtAccount
import com.budgetpilot.app.data.FinancialGoal
import com.budgetpilot.app.data.OptimizationRecommendation
import com.budgetpilot.app.data.SpendingAnalyticsResult
import com.budgetpilot.app.data.TransactionItem
import com.budgetpilot.app.data.UserProfile
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sqrt

object AnalyticsEngine {

    private val essentialCategories = setOf(
        "Housing & Rent", "Utilities", "Groceries", "Transportation", "Healthcare", "Insurance"
    )
    private val lumpyFixedCategories = setOf("Housing & Rent", "Utilities", "Insurance")

    private fun round2(v: Double): Double = round(v * 100.0) / 100.0
    private fun round3(v: Double): Double = round(v * 1000.0) / 1000.0

    private fun parseDate(raw: String): LocalDate? = try {
        LocalDate.parse(raw.take(10))
    } catch (_: Exception) {
        null
    }

    private fun solveLinearSystem(a: Array<DoubleArray>, b: DoubleArray): DoubleArray {
        val n = b.size
        val m = Array(n) { r -> DoubleArray(n + 1) { c -> if (c < n) a[r][c] else b[r] } }
        for (col in 0 until n) {
            var pivotRow = col
            for (r in col + 1 until n) {
                if (abs(m[r][col]) > abs(m[pivotRow][col])) pivotRow = r
            }
            if (abs(m[pivotRow][col]) < 1e-12) continue
            val tmp = m[col]; m[col] = m[pivotRow]; m[pivotRow] = tmp
            val pivot = m[col][col]
            for (j in col..n) m[col][j] /= pivot
            for (r in 0 until n) {
                if (r != col) {
                    val factor = m[r][col]
                    if (abs(factor) > 1e-15) {
                        for (j in col..n) m[r][j] -= factor * m[col][j]
                    }
                }
            }
        }
        return DoubleArray(n) { r -> m[r][n] }
    }

    data class RidgeFit(val beta: DoubleArray, val rSquared: Double, val rmse: Double)

    fun fitRidgeMultipleRegression(
        x: List<DoubleArray>,
        y: DoubleArray,
        ridgeLambda: Double = 0.25,
    ): RidgeFit {
        val n = y.size
        if (n == 0 || x.isEmpty()) return RidgeFit(doubleArrayOf(0.0, 0.0, 0.0, 0.0), 0.0, 0.0)
        val p = x[0].size
        val xtx = Array(p) { DoubleArray(p) }
        val xty = DoubleArray(p)
        for (i in 0 until n) {
            val row = x[i]
            val yi = y[i]
            for (j in 0 until p) {
                xty[j] += row[j] * yi
                for (k in 0 until p) xtx[j][k] += row[j] * row[k]
            }
        }
        for (j in 1 until p) xtx[j][j] += ridgeLambda
        xtx[0][0] += 1e-8

        val beta = solveLinearSystem(xtx, xty)
        val meanY = y.average()
        var ssTot = 0.0
        var ssRes = 0.0
        for (i in 0 until n) {
            var pred = 0.0
            for (j in 0 until p) pred += x[i][j] * beta[j]
            ssTot += (y[i] - meanY) * (y[i] - meanY)
            ssRes += (y[i] - pred) * (y[i] - pred)
        }
        val r2 = if (ssTot > 1e-9) (1.0 - ssRes / ssTot).coerceIn(0.0, 1.0) else 0.0
        val rmse = sqrt(ssRes / n)
        return RidgeFit(beta, round3(r2), round2(rmse))
    }

    private fun fitSimpleOls(xs: List<Double>, ys: List<Double>): Triple<Double, Double, Double> {
        val n = xs.size
        if (n < 2) {
            val slope = if (n == 1 && xs[0] > 0.0) ys[0] / xs[0] else 0.0
            return Triple(0.0, slope, 0.0)
        }
        val mx = xs.average()
        val my = ys.average()
        var sxx = 0.0
        var sxy = 0.0
        for (i in 0 until n) {
            val dx = xs[i] - mx
            sxx += dx * dx
            sxy += dx * (ys[i] - my)
        }
        if (sxx < 1e-9) return Triple(my, 0.0, 0.0)
        val slope = sxy / sxx
        val intercept = my - slope * mx
        var ssTot = 0.0
        var ssRes = 0.0
        for (i in 0 until n) {
            val pred = intercept + slope * xs[i]
            ssTot += (ys[i] - my) * (ys[i] - my)
            ssRes += (ys[i] - pred) * (ys[i] - pred)
        }
        val r2 = if (ssTot > 1e-9) (1.0 - ssRes / ssTot).coerceIn(0.0, 1.0) else 1.0
        return Triple(intercept, slope, r2)
    }

    fun runAnalytics(
        transactions: List<TransactionItem>,
        budgets: List<CategoryBudget>,
        debts: List<DebtAccount>,
        profile: UserProfile,
        goals: List<FinancialGoal> = emptyList(),
        asOf: LocalDate = LocalDate.now(),
    ): SpendingAnalyticsResult {
        val daysInMonth = asOf.lengthOfMonth()
        val dayOfMonth = asOf.dayOfMonth
        val daysRemaining = max(1, daysInMonth - dayOfMonth + 1)
        val monthStart = asOf.withDayOfMonth(1)
        val lookbackStart = asOf.minusDays(89)
        val annualInflPct = profile.annualInflationPct.coerceIn(0.0, 25.0)
        val inflRate = annualInflPct / 100.0
        val enrichedGoals = FinanceEngine.enrichGoals(goals, annualInflPct, asOf)
        val monthlyGoalConstraint = round2(enrichedGoals.sumOf { it.monthlyRequired })

        val budgetMap = budgets.associate { it.category to max(0.0, it.monthlyLimit) }
        val kindMap = budgets.associate { it.category to it.kind }

        val dailyTotal = mutableMapOf<LocalDate, Double>()
        val dailyDisc = mutableMapOf<LocalDate, Double>()
        val dailyByCatMtd = mutableMapOf<String, MutableMap<Int, Double>>()
        val histByCat = mutableMapOf<String, Double>()
        val mtdByCat = mutableMapOf<String, Double>()
        var todaySpend = 0.0
        var last7dSpend = 0.0
        var earliestDate: LocalDate? = null

        for (tx in transactions) {
            if (!tx.txType.equals("expense", ignoreCase = true)) continue
            val amt = abs(tx.amount)
            if (amt <= 0.0) continue
            val dt = parseDate(tx.date) ?: continue
            if (dt.isAfter(asOf)) continue

            val cat = tx.category.ifBlank { "Other" }
            val isDisc = (kindMap[cat] == "discretionary") || (cat !in essentialCategories && cat != "Debt Payment")

            if (!dt.isBefore(lookbackStart)) {
                if (earliestDate == null || dt.isBefore(earliestDate)) earliestDate = dt
                dailyTotal[dt] = (dailyTotal[dt] ?: 0.0) + amt
                if (isDisc) dailyDisc[dt] = (dailyDisc[dt] ?: 0.0) + amt
                histByCat[cat] = (histByCat[cat] ?: 0.0) + amt
            }
            if (!dt.isBefore(monthStart)) {
                val map = dailyByCatMtd.getOrPut(cat) { mutableMapOf() }
                map[dt.dayOfMonth] = (map[dt.dayOfMonth] ?: 0.0) + amt
                mtdByCat[cat] = (mtdByCat[cat] ?: 0.0) + amt
            }
            if (dt == asOf) todaySpend += amt
            if (!dt.isBefore(asOf.minusDays(6))) last7dSpend += amt
        }

        val xRows = mutableListOf<DoubleArray>()
        val yList = mutableListOf<Double>()
        val dailySeries = mutableListOf<DailySpendPoint>()
        var spanDays = 0

        if (earliestDate != null) {
            val spanStart = if (earliestDate.isBefore(lookbackStart)) lookbackStart else earliestDate
            spanDays = ChronoUnit.DAYS.between(spanStart, asOf).toInt() + 1
            val denom = max(1.0, (spanDays - 1).toDouble())
            for (offset in 0 until spanDays) {
                val d = spanStart.plusDays(offset.toLong())
                val spend = dailyDisc[d] ?: 0.0
                // Convert historical spend to real (today's) purchasing-power dollars so trend reflects true behavior
                val daysAgo = ChronoUnit.DAYS.between(d, asOf).coerceAtLeast(0L).toDouble()
                val realSpend = spend * (1.0 + inflRate).pow(daysAgo / 365.0)
                val isWk = d.dayOfWeek == DayOfWeek.FRIDAY || d.dayOfWeek == DayOfWeek.SATURDAY || d.dayOfWeek == DayOfWeek.SUNDAY
                val isPayday = d.dayOfMonth in 1..3 || d.dayOfMonth in 15..17
                xRows += doubleArrayOf(1.0, offset / denom, if (isWk) 1.0 else 0.0, if (isPayday) 1.0 else 0.0)
                yList += realSpend
                dailySeries += DailySpendPoint(
                    date = d.toString(),
                    discretionary = round2(spend),
                    total = round2(dailyTotal[d] ?: 0.0),
                    isWeekend = isWk,
                )
            }
        }

        val fit = fitRidgeMultipleRegression(xRows, yList.toDoubleArray(), ridgeLambda = 0.25)
        val baseBurn = round2(fit.beta.getOrElse(0) { 0.0 })
        val trendDelta = round2(fit.beta.getOrElse(1) { 0.0 })
        val weekendLift = round2(fit.beta.getOrElse(2) { 0.0 })
        val paydayLift = round2(fit.beta.getOrElse(3) { 0.0 })

        val allCats = (budgetMap.keys + mtdByCat.keys + histByCat.keys).toSortedSet()
        val histDays = max(1, if (spanDays > 0) spanDays else 30)

        val catForecasts = mutableListOf<CategoryForecast>()
        var totalMtd = 0.0
        var totalBudget = 0.0
        var totalProjected = 0.0
        var discMtd = 0.0
        var discBudget = 0.0

        for (cat in allCats) {
            val mtdVal = mtdByCat[cat] ?: 0.0
            val cap = budgetMap[cat] ?: 0.0
            val histDaily = (histByCat[cat] ?: 0.0) / histDays
            val kind = kindMap[cat] ?: if (cat in essentialCategories) "essential" else "discretionary"

            val xs = mutableListOf<Double>()
            val ys = mutableListOf<Double>()
            var running = 0.0
            val dayMap = dailyByCatMtd[cat] ?: emptyMap()
            for (dIdx in 1..dayOfMonth) {
                running += dayMap[dIdx] ?: 0.0
                xs += dIdx.toDouble()
                ys += running
            }
            val (_, slope, r2) = fitSimpleOls(xs, ys)
            val olsRate = max(0.0, slope)

            val (projectedEom, effDaily) = if (cat in lumpyFixedCategories) {
                val p = max(mtdVal, if (cap > 0.0) cap else histDaily * daysInMonth)
                p to (p / daysInMonth)
            } else {
                val w = if ((histByCat[cat] ?: 0.0) <= 0.0) 1.0 else min(1.0, dayOfMonth / 7.0)
                val blended = w * olsRate + (1.0 - w) * histDaily
                val remAfterToday = max(0, daysInMonth - dayOfMonth)
                max(mtdVal, mtdVal + blended * remAfterToday) to blended
            }

            val variance = if (cap > 0.0) projectedEom - cap else 0.0
            val pctUsed = if (cap > 0.0) mtdVal / cap * 100.0 else 0.0
            val status = when {
                cap <= 0.0 -> "unbudgeted"
                mtdVal > cap || projectedEom > cap * 1.12 -> "over_pace"
                projectedEom > cap * 0.92 -> "watch"
                else -> "on_track"
            }

            totalMtd += mtdVal
            totalBudget += cap
            totalProjected += projectedEom
            if (kind == "discretionary") {
                discMtd += mtdVal
                discBudget += cap
            }

            catForecasts += CategoryForecast(
                category = cat,
                kind = kind,
                actualMtd = round2(mtdVal),
                budgetLimit = round2(cap),
                dailyBurnRate = round2(effDaily),
                projectedEom = round2(projectedEom),
                projectedVariance = round2(variance),
                pctUsed = round2(pctUsed),
                rSquared = round3(r2),
                status = status,
            )
        }

        catForecasts.sortWith(
            compareByDescending<CategoryForecast> { if (it.budgetLimit > 0.0) it.projectedVariance else 0.0 }
                .thenByDescending { it.projectedEom }
        )

        // Enforce active financial goals directly as a monthly spending constraint
        val effectiveDiscBudget = max(0.0, discBudget - monthlyGoalConstraint)
        val remainingDisc = max(0.0, effectiveDiscBudget - discMtd)
        val dailySafe = remainingDisc / daysRemaining

        // 12-Month Inflation-Adjusted Living Cost Projection
        val monthlyBaseline = if (totalProjected > 0.0) totalProjected else totalBudget
        val monthlyInfl = (1.0 + inflRate).pow(1.0 / 12.0) - 1.0
        var proj12MoNominal = 0.0
        for (m in 1..12) {
            proj12MoNominal += monthlyBaseline * (1.0 + monthlyInfl).pow(m)
        }
        val proj12MoReal = monthlyBaseline * 12.0
        val annualInflDrag = max(0.0, proj12MoNominal - proj12MoReal)

        // Debt-linked cash-flow optimization recommendations
        val baseExtra = max(0.0, profile.extraDebtPayment)
        val baseDebtSim = FinanceEngine.simulateDebtStrategy(debts, baseExtra, "avalanche", startDate = asOf)
        val reducible = catForecasts
            .filter { it.kind == "discretionary" && it.projectedEom >= 40.0 }
            .sortedByDescending { max(0.0, it.projectedVariance) * 1.5 + it.projectedEom * 0.35 }

        val recs = reducible.take(4).map { cf ->
            val targetCut = if (cf.budgetLimit > 0.0 && cf.projectedEom > cf.budgetLimit * 1.05) {
                round(max(15.0, min(cf.projectedEom * 0.45, max(cf.projectedEom - cf.budgetLimit, cf.projectedEom * 0.20))))
            } else {
                round(max(15.0, cf.projectedEom * 0.25))
            }
            val cutPct = if (cf.projectedEom > 0.0) round(targetCut / cf.projectedEom * 100.0).toInt() else 0
            val reason = if (cf.budgetLimit > 0.0 && cf.projectedEom > cf.budgetLimit * 1.05) {
                "Trending $${cf.projectedEom.toInt()}/mo vs $${cf.budgetLimit.toInt()} budget (+$${(cf.projectedEom - cf.budgetLimit).toInt()})"
            } else {
                "High discretionary burn ($${cf.projectedEom.toInt()}/mo projected)"
            }
            val newSim = FinanceEngine.simulateDebtStrategy(debts, baseExtra + targetCut, "avalanche", startDate = asOf)
            OptimizationRecommendation(
                category = cf.category,
                currentProjected = cf.projectedEom,
                budgetLimit = cf.budgetLimit,
                suggestedMonthlyCut = targetCut,
                cutPct = cutPct,
                reason = reason,
                debtMonthsSaved = max(0, baseDebtSim.months - newSim.months),
                debtInterestSaved = round2(max(0.0, baseDebtSim.totalInterest - newSim.totalInterest)),
                newDebtFreeDate = newSim.payoffDate,
            )
        }

        val combinedSavings = recs.sumOf { it.suggestedMonthlyCut }
        val combinedSim = FinanceEngine.simulateDebtStrategy(debts, baseExtra + combinedSavings, "avalanche", startDate = asOf)

        val insights = mutableListOf<String>()
        if (spanDays >= 7) {
            if (weekendLift > 8.0) {
                insights += "Weekend Spike: You spend ~$$weekendLift/day MORE Fri–Sun (~$${(weekendLift * 12).toInt()}/mo extra)."
            } else if (weekendLift < -8.0) {
                insights += "Weekday Spend Higher: Mon–Thu runs ~$${abs(weekendLift)}/day higher than weekends."
            }
            if (paydayLift > 10.0) {
                insights += "Post-Payday Surge: Spending jumps ~$$paydayLift/day in the 3 days right after payday. Auto-sweep debt payments on payday!"
            }
            if (trendDelta > 6.0) {
                insights += "Upward Spend Drift: Daily burn rate is accelerating (+$$trendDelta/day)."
            } else if (trendDelta < -6.0) {
                insights += "Positive Momentum: Daily burn trend is dropping (-$${abs(trendDelta)}/day)."
            }
        }
        if (insights.isEmpty()) {
            insights += "Keep logging purchases or enable Chase Notification Access to detect weekend & payday spending spikes."
        }

        val eq = buildString {
            append("DailySpend = $${"%.2f".format(baseBurn)}")
            append(" ${if (trendDelta >= 0) "+" else "-"} $${"%.2f".format(abs(trendDelta))}·Trend")
            append(" ${if (weekendLift >= 0) "+" else "-"} $${"%.2f".format(abs(weekendLift))}·Weekend")
            append(" ${if (paydayLift >= 0) "+" else "-"} $${"%.2f".format(abs(paydayLift))}·Payday")
        }

        return SpendingAnalyticsResult(
            asOf = asOf.toString(),
            dayOfMonth = dayOfMonth,
            daysInMonth = daysInMonth,
            daysRemaining = daysRemaining,
            todaySpend = round2(todaySpend),
            last7dSpend = round2(last7dSpend),
            mtdTotalSpend = round2(totalMtd),
            totalMonthlyBudget = round2(totalBudget),
            projectedEomTotal = round2(totalProjected),
            projectedEomVariance = round2(totalProjected - totalBudget),
            monthlyGoalConstraint = monthlyGoalConstraint,
            dailySafeToSpend = round2(dailySafe),
            annualInflationPct = round2(annualInflPct),
            projected12MoNominal = round2(proj12MoNominal),
            projected12MoReal = round2(proj12MoReal),
            annualInflationDrag = round2(annualInflDrag),
            sampleDays = spanDays,
            rSquared = fit.rSquared,
            rmseDaily = fit.rmse,
            baseDailyBurn = baseBurn,
            trendDelta = trendDelta,
            weekendLiftDaily = weekendLift,
            postPaydayLiftDaily = paydayLift,
            equation = eq,
            behavioralInsights = insights,
            categoryForecasts = catForecasts,
            recommendations = recs,
            combinedMonthlySavings = round2(combinedSavings),
            combinedMonthsSaved = max(0, baseDebtSim.months - combinedSim.months),
            combinedInterestSaved = round2(max(0.0, baseDebtSim.totalInterest - combinedSim.totalInterest)),
            dailySeries = dailySeries.takeLast(35),
        )
    }
}
