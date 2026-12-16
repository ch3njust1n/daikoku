package com.budgetpilot.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.budgetpilot.app.data.CustomEstimateItem
import com.budgetpilot.app.data.DashboardSnapshot
import com.budgetpilot.app.data.SavedPayoffPlan
import com.budgetpilot.app.engine.FinanceEngine
import com.budgetpilot.app.ui.theme.AlertRed
import com.budgetpilot.app.ui.theme.BorderHairline
import com.budgetpilot.app.ui.theme.BrandGreen
import com.budgetpilot.app.ui.theme.InkPrimary
import com.budgetpilot.app.ui.theme.InkSecondary
import com.budgetpilot.app.ui.theme.SurfaceTint
import com.budgetpilot.app.ui.theme.SurfaceWhite
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random

private data class MobileForecastPoint(
    val month: Int,
    val date: String,
    val gpNwMean: Double,
    val gpNwLo1: Double,
    val gpNwHi1: Double,
    val gpNwLo2: Double,
    val gpNwHi2: Double,
    val gpDebtMean: Double,
    val gpDebtLo1: Double,
    val gpDebtHi1: Double,
    val gpDebtHi2: Double,
    val invP50: Double,
    val debtP50: Double,
)

private data class MobileForecastEvent(
    val month: Int,
    val date: String,
    val label: String,
    val color: Color,
)

private data class MobileAccountPayoff(
    val id: Long,
    val name: String,
    val category: String,
    val initialBalance: Double,
    val apr: Double,
    val minPayment: Double,
    val monthlyPayNow: Double,
    val paidOffMonth: Int?,
    val paidOffDate: String,
    val totalInterest: Double,
)

private data class StrategyOutcome(
    val months: Int,
    val totalInterest: Double,
    val payoffDate: String,
)

private data class MobileOptimization(
    val recommendedStrategy: String,
    val avalanche: StrategyOutcome,
    val snowball: StrategyOutcome,
    val minimumsOnly: StrategyOutcome,
    val interestSavedVsMinimums: Double,
    val interestSavedVsSnowball: Double,
    val monthsSavedVsMinimums: Int,
    val extra100InterestSaved: Double,
)

private data class MobileForecastResult(
    val years: Int,
    val monthlyNetPay: Double,
    val monthlyDebtBudget: Double,
    val extraDebtMonthly: Double,
    val cashflowSurplus: Double,
    val totalDebt: Double,
    val timeline: List<MobileForecastPoint>,
    val accounts: List<MobileAccountPayoff>,
    val optimization: MobileOptimization,
    val events: List<MobileForecastEvent>,
    val cardsPaidDate: String,
    val debtFreeDate: String,
    val netWorthZeroDate: String,
    val netWorth100kDate: String,
)

private data class GpBandPoint(
    val mean: Double,
    val lo1: Double,
    val hi1: Double,
    val lo2: Double,
    val hi2: Double,
)

private fun gpSmoothBand(means: DoubleArray, stds: DoubleArray, lengthScale: Double): List<GpBandPoint> {
    val n = means.size
    return List(n) { i ->
        if (i == 0) {
            val m0 = means[0]
            GpBandPoint(m0, m0, m0, m0, m0)
        } else {
            var wSum = 0.0
            var mSum = 0.0
            var sSum = 0.0
            for (j in 0 until n) {
                val dist = (i - j) / lengthScale
                val k = exp(-0.5 * dist * dist)
                wSum += k
                mSum += k * means[j]
                sSum += k * stds[j]
            }
            val mu = mSum / wSum
            val sd = (sSum / wSum) * min(1.0, sqrt(i / 3.0))
            GpBandPoint(
                mean = mu,
                lo1 = mu - sd,
                hi1 = mu + sd,
                lo2 = mu - 1.96 * sd,
                hi2 = mu + 1.96 * sd,
            )
        }
    }
}

private fun runMobileForecast(
    snap: DashboardSnapshot,
    years: Int,
    strategy: String,
    grossAnnual: Double,
    estRent: Double,
    estFood: Double,
    estUtilities: Double,
    estOtherLiving: Double,
    estSavings: Double,
    estInvest: Double,
    customTotal: Double,
    lumpSum: Double,
    equityValue: Double = 0.0,
    expectedReturnPct: Double,
    inflationPct: Double,
    realDollars: Boolean,
): MobileForecastResult {
    val months = years * 12
    val trials = 160
    val effectiveGross = grossAnnual.takeIf { it > 0.0 } ?: snap.profile.grossAnnual
    val netPay = if (abs(effectiveGross - snap.profile.grossAnnual) > 1.0) {
        FinanceEngine.calculatePaycheck(
            snap.profile.copy(payType = "salary", grossAnnual = effectiveGross),
        ).monthlyNetBudgetBase
    } else {
        snap.paycheck.monthlyNetBudgetBase
    }.takeIf { it > 0.0 } ?: 7182.0
    val startInv = snap.investments.sumOf { max(0.0, it.balance) }
    val activeDebts = snap.debts.filter { it.balance > 0.01 }
    val totalDebt = activeDebts.sumOf { it.balance }
    val totalMins = activeDebts.sumOf { it.minPayment }
    val livingAndAlloc = estRent + estFood + estUtilities + estOtherLiving + estSavings + estInvest + customTotal
    val surplus = netPay - livingAndAlloc - totalMins
    val extraMonthly = max(0.0, surplus)
    val debtBudget = totalMins + extraMonthly

    val today = LocalDate.now()
    fun dateForMonth(m: Int): String {
        val d = today.plusMonths(m.toLong())
        return "%04d-%02d".format(d.year, d.monthValue)
    }

    // Deterministic per-account payoff schedule
    class DetDebt(
        val id: Long,
        val name: String,
        val category: String,
        val initBal: Double,
        var bal: Double,
        val apr: Double,
        val minPay: Double,
        var m1Pay: Double = 0.0,
        var totalInt: Double = 0.0,
        var paidMonth: Int? = null,
    )

    val detList = activeDebts.map { DetDebt(it.id, it.name, it.category, it.balance, it.balance, it.apr, it.minPayment) }
        .let { list ->
            if (strategy == "snowball") list.sortedWith(compareBy<DetDebt> { it.bal }.thenByDescending { it.apr })
            else list.sortedWith(compareByDescending<DetDebt> { it.apr }.thenBy { it.bal })
        }

    var remLumpDet = lumpSum
    for (d in detList) {
        if (remLumpDet <= 0.01) break
        val p = min(d.bal, remLumpDet)
        d.bal -= p
        remLumpDet -= p
        if (d.bal <= 0.01) {
            d.bal = 0.0
            d.paidMonth = 0
        }
    }

    for (m in 1..360) {
        if (detList.all { it.bal <= 0.01 }) break
        for (d in detList) {
            if (d.bal > 0.01) {
                val intr = d.bal * (d.apr / 100.0 / 12.0)
                d.bal += intr
                d.totalInt += intr
            }
        }
        var cash = debtBudget
        for (d in detList) {
            if (d.bal <= 0.01) continue
            val p = min(d.bal, min(d.minPay, cash))
            d.bal -= p
            cash -= p
            if (m == 1) d.m1Pay += p
            if (d.bal <= 0.01) {
                d.bal = 0.0
                if (d.paidMonth == null) d.paidMonth = m
            }
        }
        for (d in detList) {
            if (cash <= 0.01) break
            if (d.bal <= 0.01) continue
            val p = min(d.bal, cash)
            d.bal -= p
            cash -= p
            if (m == 1) d.m1Pay += p
            if (d.bal <= 0.01) {
                d.bal = 0.0
                if (d.paidMonth == null) d.paidMonth = m
            }
        }
    }

    val acctPayoffs = detList.map { d ->
        MobileAccountPayoff(
            id = d.id,
            name = d.name,
            category = d.category,
            initialBalance = d.initBal,
            apr = d.apr,
            minPayment = d.minPay,
            monthlyPayNow = d.m1Pay,
            paidOffMonth = d.paidMonth,
            paidOffDate = d.paidMonth?.let { dateForMonth(it) } ?: ">30 yrs",
            totalInterest = d.totalInt,
        )
    }.sortedWith(compareBy<MobileAccountPayoff> { it.paidOffMonth ?: 9999 }.thenByDescending { it.apr })

    // Strategy Optimization: Avalanche vs Snowball vs Minimums-Only + marginal +$100/mo
    fun simulateStrategy(strat: String, extraCash: Double): StrategyOutcome {
        val sorted = activeDebts.let { list ->
            if (strat == "snowball") list.sortedWith(compareBy({ it.balance }, { -it.apr }))
            else list.sortedWith(compareBy({ -it.apr }, { it.balance }))
        }
        val bals = sorted.map { it.balance }.toDoubleArray()
        val aprs = sorted.map { it.apr }.toDoubleArray()
        val mins = sorted.map { it.minPayment }.toDoubleArray()
        var remL = lumpSum
        for (i in bals.indices) {
            if (remL <= 0.01) break
            val p = min(bals[i], remL)
            bals[i] -= p
            remL -= p
        }
        var totInt = 0.0
        var lastMo = 0
        for (m in 1..360) {
            if (bals.all { it <= 0.01 }) break
            lastMo = m
            for (i in bals.indices) {
                if (bals[i] > 0.01) {
                    val intr = bals[i] * (aprs[i] / 100.0 / 12.0)
                    bals[i] += intr
                    totInt += intr
                }
            }
            var c = totalMins + extraCash
            for (i in bals.indices) {
                if (bals[i] <= 0.01) continue
                val p = min(bals[i], min(mins[i], c))
                bals[i] -= p
                c -= p
            }
            for (i in bals.indices) {
                if (c <= 0.01) break
                if (bals[i] <= 0.01) continue
                val p = min(bals[i], c)
                bals[i] -= p
                c -= p
            }
        }
        return StrategyOutcome(lastMo, totInt, dateForMonth(lastMo))
    }

    val optAv = simulateStrategy("avalanche", extraMonthly)
    val optSb = simulateStrategy("snowball", extraMonthly)
    val optMin = simulateStrategy("avalanche", 0.0)
    val optPlus100 = simulateStrategy(strategy, extraMonthly + 100.0)
    val activeOpt = if (strategy == "snowball") optSb else optAv

    val optimization = MobileOptimization(
        recommendedStrategy = if (optAv.totalInterest <= optSb.totalInterest) "avalanche" else "snowball",
        avalanche = optAv,
        snowball = optSb,
        minimumsOnly = optMin,
        interestSavedVsMinimums = max(0.0, optMin.totalInterest - optAv.totalInterest),
        interestSavedVsSnowball = max(0.0, optSb.totalInterest - optAv.totalInterest),
        monthsSavedVsMinimums = max(0, optMin.months - optAv.months),
        extra100InterestSaved = max(0.0, activeOpt.totalInterest - optPlus100.totalInterest),
    )

    // Stochastic Monte Carlo paths -> RBF Gaussian Process posterior smoothing
    val muM = (expectedReturnPct / 100.0) / 12.0
    val sigM = 0.15 / sqrt(12.0)
    val driftM = muM - 0.5 * sigM * sigM
    val inflM = (1.0 + inflationPct / 100.0).pow(1.0 / 12.0)
    val hysaM = 0.04 / 12.0
    val rng = Random(20261206)

    fun nextGauss(): Double {
        val u1 = rng.nextDouble().coerceAtLeast(1e-7)
        val u2 = rng.nextDouble()
        return sqrt(-2.0 * ln(u1)) * kotlin.math.cos(2.0 * Math.PI * u2)
    }

    val nwSamples = Array(months + 1) { DoubleArray(trials) }
    val invSamples = Array(months + 1) { DoubleArray(trials) }
    val debtSamples = Array(months + 1) { DoubleArray(trials) }

    val cardsMs = mutableListOf<Int>()
    val debtFreeMs = mutableListOf<Int>()
    val nwZeroMs = mutableListOf<Int>()
    val nw100kMs = mutableListOf<Int>()

    for (t in 0 until trials) {
        val bals = detList.map { it.initBal }.toDoubleArray()
        val aprs = detList.map { it.apr }.toDoubleArray()
        val mins = detList.map { it.minPay }.toDoubleArray()
        val isCard = detList.map { it.category == "Credit Card" }.toBooleanArray()

        var remL = lumpSum
        for (i in bals.indices) {
            if (remL <= 0.01) break
            val p = min(bals[i], remL)
            bals[i] -= p
            remL -= p
        }
        var inv = startInv + remL
        var cashSav = 0.0
        var deflator = 1.0

        var cDone: Int? = if (bals.indices.none { isCard[it] && bals[it] > 0.01 }) 0 else null
        var dDone: Int? = if (bals.sum() <= 0.01) 0 else null
        var zDone: Int? = if (inv + equityValue - bals.sum() >= 0.0) 0 else null
        var hkDone: Int? = if (inv + equityValue - bals.sum() >= 100_000.0) 0 else null

        nwSamples[0][t] = inv + equityValue - bals.sum()
        invSamples[0][t] = inv
        debtSamples[0][t] = bals.sum()

        for (m in 1..months) {
            deflator *= inflM
            val shock = (nextGauss() * 280.0).coerceIn(-600.0, 600.0)
            var avail = max(totalMins, debtBudget - shock)

            for (i in bals.indices) {
                if (bals[i] > 0.0) bals[i] += bals[i] * (aprs[i] / 100.0 / 12.0)
            }
            for (i in bals.indices) {
                if (bals[i] <= 0.0) continue
                val p = min(bals[i], min(mins[i], avail))
                bals[i] -= p
                avail -= p
            }
            for (i in bals.indices) {
                if (avail <= 0.01) break
                if (bals[i] <= 0.0) continue
                val p = min(bals[i], avail)
                bals[i] -= p
                avail -= p
            }

            cashSav = cashSav * (1.0 + hysaM) + estSavings
            inv = inv * exp(driftM + sigM * nextGauss()) + estInvest + max(0.0, avail)

            val curDebt = bals.sum()
            val curCards = bals.indices.sumOf { if (isCard[it]) bals[it] else 0.0 }
            val scale = if (realDollars) deflator else 1.0
            val adjNw = (inv + cashSav + equityValue - curDebt) / scale

            nwSamples[m][t] = adjNw
            invSamples[m][t] = inv / scale
            debtSamples[m][t] = curDebt / scale

            if (cDone == null && curCards <= 0.01) cDone = m
            if (dDone == null && curDebt <= 0.01) dDone = m
            if (zDone == null && adjNw >= 0.0) zDone = m
            if (hkDone == null && adjNw >= 100_000.0) hkDone = m
        }
        cDone?.let { cardsMs += it }
        dDone?.let { debtFreeMs += it }
        zDone?.let { nwZeroMs += it }
        hkDone?.let { nw100kMs += it }
    }

    fun meanOf(arr: DoubleArray): Double = arr.sum() / arr.size.coerceAtLeast(1)
    fun stdOf(arr: DoubleArray, mean: Double): Double {
        var acc = 0.0
        for (v in arr) acc += (v - mean) * (v - mean)
        return sqrt(acc / arr.size.coerceAtLeast(1))
    }
    fun pct(arr: DoubleArray, p: Double): Double {
        val copy = arr.sortedArray()
        val idx = ((p / 100.0) * (copy.size - 1)).toInt().coerceIn(0, copy.lastIndex)
        return copy[idx]
    }
    fun medMonth(list: List<Int>): Int? {
        if (list.isEmpty()) return null
        val s = list.sorted()
        return s[s.size / 2]
    }
    fun medDate(list: List<Int>): String = medMonth(list)?.let { dateForMonth(it) } ?: ">${years} yrs"

    val nwMeans = DoubleArray(months + 1) { m -> meanOf(nwSamples[m]) }
    val nwStds = DoubleArray(months + 1) { m -> stdOf(nwSamples[m], nwMeans[m]) }
    val debtMeans = DoubleArray(months + 1) { m -> meanOf(debtSamples[m]) }
    val debtStds = DoubleArray(months + 1) { m -> stdOf(debtSamples[m], debtMeans[m]) }

    val gpNw = gpSmoothBand(nwMeans, nwStds, lengthScale = 3.5)
    val gpDebt = gpSmoothBand(debtMeans, debtStds, lengthScale = 3.0)

    val tl = (0..months).map { m ->
        MobileForecastPoint(
            month = m,
            date = dateForMonth(m),
            gpNwMean = gpNw[m].mean,
            gpNwLo1 = gpNw[m].lo1,
            gpNwHi1 = gpNw[m].hi1,
            gpNwLo2 = gpNw[m].lo2,
            gpNwHi2 = gpNw[m].hi2,
            gpDebtMean = max(0.0, gpDebt[m].mean),
            gpDebtLo1 = max(0.0, gpDebt[m].lo1),
            gpDebtHi1 = max(0.0, gpDebt[m].hi1),
            gpDebtHi2 = max(0.0, gpDebt[m].hi2),
            invP50 = pct(invSamples[m], 50.0),
            debtP50 = pct(debtSamples[m], 50.0),
        )
    }

    val events = mutableListOf<MobileForecastEvent>()
    acctPayoffs.forEach { a ->
        val pm = a.paidOffMonth
        if (pm != null && pm in 1..months) {
            val isCard = a.category.equals("Credit Card", ignoreCase = true)
            events += MobileForecastEvent(
                month = pm,
                date = dateForMonth(pm),
                label = "${a.name} paid off",
                color = if (isCard) Color(0xFF6B8AFF) else Color(0xFFA78BFA),
            )
        }
    }
    medMonth(nwZeroMs)?.takeIf { it in 1..months }?.let { m ->
        events += MobileForecastEvent(m, dateForMonth(m), "Net Worth > $0", Color(0xFFFBBF24))
    }
    medMonth(debtFreeMs)?.takeIf { it in 1..months }?.let { m ->
        events += MobileForecastEvent(m, dateForMonth(m), "100% Debt-Free", Color(0xFF34D399))
    }
    medMonth(nw100kMs)?.takeIf { it in 1..months }?.let { m ->
        events += MobileForecastEvent(m, dateForMonth(m), "Net Worth $100k", Color(0xFF34D399))
    }

    return MobileForecastResult(
        years = years,
        monthlyNetPay = netPay,
        monthlyDebtBudget = debtBudget,
        extraDebtMonthly = extraMonthly,
        cashflowSurplus = surplus,
        totalDebt = totalDebt,
        timeline = tl,
        accounts = acctPayoffs,
        optimization = optimization,
        events = events.sortedBy { it.month },
        cardsPaidDate = medDate(cardsMs),
        debtFreeDate = medDate(debtFreeMs),
        netWorthZeroDate = medDate(nwZeroMs),
        netWorth100kDate = medDate(nw100kMs),
    )
}

@Composable
fun ForecastScreen(
    snap: DashboardSnapshot,
    savedPayoffPlan: SavedPayoffPlan? = null,
    onSavePlan: (SavedPayoffPlan) -> Unit,
    onAddDebt: (String, String, Double, Double, Double) -> Unit,
    onDeleteDebt: (Long) -> Unit,
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item { Spacer(Modifier.height(4.dp)) }
        item {
            ForecastSectionContent(
                snap = snap,
                savedPayoffPlan = savedPayoffPlan,
                onSavePlan = onSavePlan,
                onAddDebt = onAddDebt,
                onDeleteDebt = onDeleteDebt,
            )
        }
        item { Spacer(Modifier.height(84.dp)) }
    }
}

@Composable
fun ForecastSectionContent(
    snap: DashboardSnapshot,
    savedPayoffPlan: SavedPayoffPlan? = null,
    onSavePlan: (SavedPayoffPlan) -> Unit,
    onAddDebt: ((String, String, Double, Double, Double) -> Unit)? = null,
    onDeleteDebt: ((Long) -> Unit)? = null,
) {
    var years by remember { mutableIntStateOf(savedPayoffPlan?.years ?: 5) }
    var chartMode by remember { mutableStateOf("debt_gp") } // "debt_gp" | "nw_gp"
    var strategy by remember {
        mutableStateOf(
            when ((savedPayoffPlan?.strategy ?: snap.profile.debtStrategy).lowercase()) {
                "snowball" -> "snowball"
                else -> "avalanche"
            },
        )
    }
    var realDollars by remember { mutableStateOf(savedPayoffPlan?.realDollars ?: true) }

    val initGross = (savedPayoffPlan?.grossAnnual?.takeIf { it > 0.0 } ?: snap.profile.grossAnnual.takeIf { it > 0.0 } ?: 135000.0)
        .toFloat().coerceIn(50000f, 400000f)
    var grossAnnual by remember { mutableFloatStateOf(initGross) }
    var estRent by remember {
        mutableFloatStateOf((savedPayoffPlan?.estRent ?: snap.profile.candidateRent).toFloat().coerceIn(0f, 4500f))
    }
    var estFood by remember {
        mutableFloatStateOf((savedPayoffPlan?.estFood ?: 650.0).toFloat().coerceIn(0f, 2000f))
    }
    var estUtilities by remember {
        mutableFloatStateOf((savedPayoffPlan?.estUtilities ?: snap.profile.utilitiesMonthly).toFloat().coerceIn(0f, 600f))
    }
    var estOther by remember {
        mutableFloatStateOf((savedPayoffPlan?.estOtherLiving ?: 600.0).toFloat().coerceIn(0f, 2000f))
    }
    var estSavings by remember {
        mutableFloatStateOf((savedPayoffPlan?.estSavings ?: 400.0).toFloat().coerceIn(0f, 2500f))
    }
    var estInvest by remember {
        mutableFloatStateOf((savedPayoffPlan?.estInvest ?: 300.0).toFloat().coerceIn(0f, 2500f))
    }
    var equitySharesText by remember {
        val sh = savedPayoffPlan?.equityShares ?: 0.0
        mutableStateOf(if (sh > 0.0) (if (sh == sh.toLong().toDouble()) sh.toLong().toString() else sh.toString()) else "")
    }
    var equitySharePrice by remember {
        mutableFloatStateOf((savedPayoffPlan?.equitySharePrice ?: 0.0).toFloat().coerceIn(0f, 250f))
    }
    var lumpSum by remember {
        mutableFloatStateOf((savedPayoffPlan?.lumpSum ?: 0.0).toFloat().coerceIn(0f, 15000f))
    }
    var expectedReturn by remember {
        mutableFloatStateOf((savedPayoffPlan?.expectedReturnPct ?: 8.0).toFloat().coerceIn(3f, 14f))
    }
    var inflationPct by remember {
        mutableFloatStateOf((savedPayoffPlan?.inflationPct ?: snap.profile.annualInflationPct).toFloat().coerceIn(1f, 6f))
    }

    var customItems by remember {
        mutableStateOf<List<Pair<String, Double>>>(
            savedPayoffPlan?.customItems?.map { it.name to it.amount } ?: emptyList(),
        )
    }
    var customName by remember { mutableStateOf("") }
    var customAmt by remember { mutableStateOf("") }

    // Live-hydrate sliders & custom items whenever a synced SavedPayoffPlan arrives from Desktop or Agent
    LaunchedEffect(savedPayoffPlan) {
        val sp = savedPayoffPlan ?: return@LaunchedEffect
        years = sp.years.coerceIn(3, 10)
        strategy = if (sp.strategy.equals("snowball", ignoreCase = true)) "snowball" else "avalanche"
        realDollars = sp.realDollars
        if (sp.grossAnnual > 0.0) grossAnnual = sp.grossAnnual.toFloat().coerceIn(50000f, 400000f)
        estRent = sp.estRent.toFloat().coerceIn(0f, 4500f)
        estFood = sp.estFood.toFloat().coerceIn(0f, 2000f)
        estUtilities = sp.estUtilities.toFloat().coerceIn(0f, 600f)
        estOther = sp.estOtherLiving.toFloat().coerceIn(0f, 2000f)
        estSavings = sp.estSavings.toFloat().coerceIn(0f, 2500f)
        estInvest = sp.estInvest.toFloat().coerceIn(0f, 2500f)
        equitySharesText = if (sp.equityShares > 0.0) {
            if (sp.equityShares == sp.equityShares.toLong().toDouble()) sp.equityShares.toLong().toString() else sp.equityShares.toString()
        } else ""
        equitySharePrice = sp.equitySharePrice.toFloat().coerceIn(0f, 250f)
        lumpSum = sp.lumpSum.toFloat().coerceIn(0f, 15000f)
        expectedReturn = sp.expectedReturnPct.toFloat().coerceIn(3f, 14f)
        inflationPct = sp.inflationPct.toFloat().coerceIn(1f, 6f)
        customItems = sp.customItems.map { it.name to it.amount }
    }

    // Collapsible manual debt add form inside unified Payoff Schedule
    var showAddDebt by remember { mutableStateOf(false) }
    var debtName by remember { mutableStateOf("") }
    var debtCat by remember { mutableStateOf("Credit Card") }
    var debtBal by remember { mutableStateOf("") }
    var debtApr by remember { mutableStateOf("") }
    var debtMin by remember { mutableStateOf("") }

    val customTotal = customItems.sumOf { it.second }
    val equityShares = (equitySharesText.toDoubleOrNull() ?: 0.0).coerceAtLeast(0.0)
    val equityValue = equityShares * equitySharePrice.toDouble()

    val fc = remember(
        snap.debts, snap.investments, snap.profile, years, strategy, grossAnnual,
        estRent, estFood, estUtilities, estOther, estSavings, estInvest,
        customTotal, lumpSum, equityValue, expectedReturn, inflationPct, realDollars,
    ) {
        runMobileForecast(
            snap = snap,
            years = years,
            strategy = strategy,
            grossAnnual = grossAnnual.toDouble(),
            estRent = estRent.toDouble(),
            estFood = estFood.toDouble(),
            estUtilities = estUtilities.toDouble(),
            estOtherLiving = estOther.toDouble(),
            estSavings = estSavings.toDouble(),
            estInvest = estInvest.toDouble(),
            customTotal = customTotal,
            lumpSum = lumpSum.toDouble(),
            equityValue = equityValue,
            expectedReturnPct = expectedReturn.toDouble(),
            inflationPct = inflationPct.toDouble(),
            realDollars = realDollars,
        )
    }

    val end = fc.timeline.last()
    val deficit = fc.cashflowSurplus < 0.0
    val opt = fc.optimization
    val isDebtMode = chartMode == "debt_gp"
    val activeOutcome = if (strategy == "snowball") opt.snowball else opt.avalanche

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        // Synced Saved Payoff Plan banner (matches Desktop)
        if (savedPayoffPlan != null) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = Color(0xFF0E231D),
                border = BorderStroke(1.dp, Color(0xFF34D399).copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StatusPill("Saved Payoff Plan", positive = true)
                        if (savedPayoffPlan.savedAt.isNotBlank()) {
                            Text(
                                "Saved ${savedPayoffPlan.savedAt}",
                                style = MaterialTheme.typography.labelSmall,
                                color = InkSecondary,
                            )
                        }
                    }
                    val debtBudg = if (savedPayoffPlan.monthlyDebtBudget > 0.0) savedPayoffPlan.monthlyDebtBudget else fc.monthlyDebtBudget
                    val dfDate = savedPayoffPlan.debtFreeDate.ifBlank { fc.debtFreeDate }
                    Text(
                        "${savedPayoffPlan.strategy.uppercase()} • Debt Budget ${fmtMoney(debtBudg)}/mo → Debt-Free $dfDate",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = InkPrimary,
                    )
                }
            }
        }
        // Horizon Pills (3Y | 5Y | 10Y)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(SurfaceTint)
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            listOf(3, 5, 10).forEach { yr ->
                val sel = years == yr
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(9.dp))
                        .background(if (sel) SurfaceWhite else Color.Transparent)
                        .clickable { years = yr }
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "$yr Years",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (sel) InkPrimary else InkSecondary,
                    )
                }
            }
        }

        // 1. Hero GP Regression & Optimization Card
        SectionCard {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (isDebtMode) "Debt Payoff GP" else "${fc.years}Y Net Worth GP",
                    style = MaterialTheme.typography.titleSmall,
                    color = InkSecondary,
                )
                // Chart mode pill switch: Debt GP | Net Worth GP
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .background(SurfaceTint)
                        .padding(2.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    listOf("debt_gp" to "Debt GP", "nw_gp" to "Net Worth").forEach { (id, lbl) ->
                        val sel = chartMode == id
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(7.dp))
                                .background(if (sel) SurfaceWhite else Color.Transparent)
                                .clickable { chartMode = id }
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                        ) {
                            Text(
                                lbl,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (sel) InkPrimary else InkSecondary,
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(6.dp))
            if (isDebtMode) {
                Text(
                    fc.debtFreeDate,
                    fontSize = 34.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF34D399),
                    letterSpacing = (-0.8).sp,
                )
                Text(
                    "${fmtMoney(fc.totalDebt)} debt • ${fmtMoney(activeOutcome.totalInterest)} total interest • ${activeOutcome.months} mo",
                    style = MaterialTheme.typography.bodySmall,
                    color = InkSecondary,
                )
            } else {
                Text(
                    fmtMoney(end.gpNwMean),
                    fontSize = 34.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (end.gpNwMean >= 0) Color(0xFF34D399) else InkPrimary,
                    letterSpacing = (-0.8).sp,
                )
                Text(
                    "±1σ ${fmtMoney(end.gpNwLo1)} – ${fmtMoney(end.gpNwHi1)} • ${if (realDollars) "Today's $" else "Nominal"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = InkSecondary,
                )
            }

            // Optimization insight banner
            if (fc.totalDebt > 0.01) {
                Spacer(Modifier.height(10.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(SurfaceTint)
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                ) {
                    val recName = if (opt.recommendedStrategy == "snowball") "Snowball" else "Avalanche"
                    val vsSb = if (opt.interestSavedVsSnowball > 1.0) " & ${fmtMoney(opt.interestSavedVsSnowball)} vs Snowball" else ""
                    val plus100 = if (opt.extra100InterestSaved > 1.0) " • +$100/mo saves ${fmtMoney(opt.extra100InterestSaved)}" else ""
                    Text(
                        "Optimal: $recName saves ${fmtMoney(opt.interestSavedVsMinimums)} (${opt.monthsSavedVsMinimums} mo) vs minimums$vsSb$plus100",
                        style = MaterialTheme.typography.bodySmall,
                        color = InkPrimary,
                        lineHeight = 18.sp,
                    )
                }
            }

            Spacer(Modifier.height(14.dp))
            GpForecastCanvas(fc.timeline, events = fc.events, isDebtMode = isDebtMode)
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Text("Cards Paid", style = MaterialTheme.typography.labelSmall, color = InkSecondary)
                    Text(fc.cardsPaidDate, fontWeight = FontWeight.Bold, color = BrandGreen)
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Debt-Free", style = MaterialTheme.typography.labelSmall, color = InkSecondary)
                    Text(fc.debtFreeDate, fontWeight = FontWeight.Bold, color = Color(0xFF34D399))
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("NW > $0", style = MaterialTheme.typography.labelSmall, color = InkSecondary)
                    Text(fc.netWorthZeroDate, fontWeight = FontWeight.Bold, color = InkPrimary)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("NW > $100k", style = MaterialTheme.typography.labelSmall, color = InkSecondary)
                    Text(fc.netWorth100kDate, fontWeight = FontWeight.Bold, color = Color(0xFFA78BFA))
                }
            }
        }

        // 2. Single Unified Payoff Schedule (Balance, APR, Monthly Pay, Payoff Date, Total Interest)
        SectionCard {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Payoff schedule", style = MaterialTheme.typography.titleMedium, color = InkPrimary)
                    StatusPill(if (strategy == "snowball") "Snowball" else "Avalanche", positive = true)
                }
                if (onAddDebt != null) {
                    Text(
                        if (showAddDebt) "Done" else "+ Add",
                        style = MaterialTheme.typography.labelMedium,
                        color = BrandGreen,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable { showAddDebt = !showAddDebt },
                    )
                }
            }

            if (onAddDebt != null) {
                AnimatedVisibility(visible = showAddDebt) {
                    Column(
                        modifier = Modifier.padding(top = 12.dp, bottom = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = debtName,
                            onValueChange = { debtName = it },
                            label = { Text("Account name") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        SimpleDropdown(
                            label = "Type",
                            selectedLabel = debtCat,
                            options = listOf("Credit Card", "Student Loan", "Miscellaneous", "Auto Loan", "Personal Loan").map { it to it },
                            onSelected = { debtCat = it },
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = debtBal,
                                onValueChange = { debtBal = it },
                                label = { Text("Balance") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedTextField(
                                value = debtApr,
                                onValueChange = { debtApr = it },
                                label = { Text("APR %") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                modifier = Modifier.weight(0.8f),
                            )
                            OutlinedTextField(
                                value = debtMin,
                                onValueChange = { debtMin = it },
                                label = { Text("Min/mo") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                modifier = Modifier.weight(0.9f),
                            )
                        }
                        Button(
                            onClick = {
                                val b = debtBal.toDoubleOrNull() ?: 0.0
                                val a = debtApr.toDoubleOrNull() ?: 0.0
                                val m = debtMin.toDoubleOrNull() ?: 0.0
                                if (debtName.isNotBlank() && b > 0) {
                                    onAddDebt(debtName.trim(), debtCat, b, a, m)
                                    debtName = ""
                                    debtBal = ""
                                    debtApr = ""
                                    debtMin = ""
                                    showAddDebt = false
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Add debt account") }
                        HorizontalDivider(color = BorderHairline, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            if (fc.accounts.isEmpty()) {
                Text("No active debts — you're debt-free!", style = MaterialTheme.typography.bodyMedium, color = InkSecondary)
            } else {
                var nelnetExpanded by remember { mutableStateOf(false) }
                val maxMo = max(1, fc.accounts.maxOf { it.paidOffMonth ?: 1 })
                val nelnetLoans = fc.accounts.filter {
                    it.category.equals("Student Loan", ignoreCase = true) ||
                        it.name.contains("nelnet", ignoreCase = true)
                }
                val otherAccounts = fc.accounts.filterNot {
                    it.category.equals("Student Loan", ignoreCase = true) ||
                        it.name.contains("nelnet", ignoreCase = true)
                }

                // Chronological rows: individual non-Nelnet accounts + 1 collapsible Nelnet total row
                val displayItems = mutableListOf<Pair<Int, Any>>()
                otherAccounts.forEach { a -> displayItems += (a.paidOffMonth ?: 9999) to a }
                if (nelnetLoans.size == 1) {
                    val only = nelnetLoans.first()
                    displayItems += (only.paidOffMonth ?: 9999) to only
                } else if (nelnetLoans.size > 1) {
                    val lastMo = if (nelnetLoans.any { it.paidOffMonth == null }) 9999 else nelnetLoans.maxOf { it.paidOffMonth ?: 0 }
                    displayItems += lastMo to nelnetLoans
                }
                displayItems.sortBy { it.first }

                displayItems.forEachIndexed { idx, (_, item) ->
                    if (idx > 0) HorizontalDivider(color = BorderHairline, modifier = Modifier.padding(vertical = 10.dp))
                    if (item is MobileAccountPayoff) {
                        PayoffAccountRow(
                            a = item,
                            maxMo = maxMo,
                            onDeleteDebt = onDeleteDebt,
                        )
                    } else {
                        @Suppress("UNCHECKED_CAST")
                        val group = item as List<MobileAccountPayoff>
                        val totalBal = group.sumOf { it.initialBalance }
                        val weightedApr = if (totalBal > 0.0) group.sumOf { it.initialBalance * it.apr } / totalBal else 0.0
                        val totalPay = group.sumOf { it.monthlyPayNow }
                        val totalMin = group.sumOf { it.minPayment }
                        val totalInt = group.sumOf { it.totalInterest }
                        val isTarget = totalPay > totalMin + 1.0
                        val hasNullMo = group.any { it.paidOffMonth == null }
                        val lastLoan = group.maxByOrNull { it.paidOffMonth ?: 9999 }
                        val finalMo = if (hasNullMo) null else lastLoan?.paidOffMonth
                        val finalDate = if (hasNullMo) ">30 yrs" else (lastLoan?.paidOffDate ?: "—")
                        val frac = ((finalMo ?: maxMo).toFloat() / maxMo).coerceIn(0.06f, 1f)

                        Column(Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { nelnetExpanded = !nelnetExpanded }
                                    .padding(vertical = 2.dp),
                            ) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Text(
                                                "Nelnet Student Loans",
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = InkPrimary,
                                            )
                                            Text(
                                                "${group.size} loans ${if (nelnetExpanded) "▴" else "▾"}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = BrandGreen,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                        }
                                        Text(
                                            "${fmtMoney(totalBal, 2)} • ${"%.2f".format(weightedApr)}% avg APR",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = InkSecondary,
                                        )
                                    }
                                    Text(
                                        finalDate,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF34D399),
                                    )
                                }
                                Spacer(Modifier.height(4.dp))
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(
                                        "Pay ${fmtMoney(totalPay)}/mo${if (isTarget) " (combined)" else " (combined min)"}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (isTarget) BrandGreen else InkSecondary,
                                        fontWeight = if (isTarget) FontWeight.SemiBold else FontWeight.Normal,
                                    )
                                    Text(
                                        "${finalMo ?: "—"} mo • ${fmtMoney(totalInt)} interest",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color(0xFFFBBF24),
                                    )
                                }
                                Spacer(Modifier.height(6.dp))
                                LinearProgressIndicator(
                                    progress = { frac },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(5.dp)
                                        .clip(RoundedCornerShape(99.dp)),
                                    color = BrandGreen,
                                    trackColor = SurfaceTint,
                                )
                            }

                            AnimatedVisibility(visible = nelnetExpanded) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 10.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(SurfaceTint)
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                ) {
                                    group.forEachIndexed { subIdx, loan ->
                                        if (subIdx > 0) {
                                            HorizontalDivider(
                                                color = BorderHairline,
                                                modifier = Modifier.padding(vertical = 8.dp),
                                            )
                                        }
                                        PayoffAccountRow(
                                            a = loan,
                                            maxMo = maxMo,
                                            onDeleteDebt = onDeleteDebt,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. Monthly Estimates & Payoff Plan Controls Card
        SectionCard {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Monthly estimates", style = MaterialTheme.typography.titleMedium, color = InkPrimary)
                StatusPill(
                    text = if (deficit) "Deficit ${fmtMoney(fc.cashflowSurplus)}" else "${fmtMoney(fc.monthlyDebtBudget)}/mo debt",
                    positive = !deficit,
                    alert = deficit,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "Net pay ${fmtMoney(fc.monthlyNetPay)}/mo − estimates = ${fmtMoney(fc.extraDebtMonthly)}/mo extra above minimums",
                style = MaterialTheme.typography.bodySmall,
                color = InkSecondary,
            )
            Spacer(Modifier.height(12.dp))

            // Avalanche / Snowball toggle
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(SurfaceTint)
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                listOf("avalanche" to "Avalanche (Optimal)", "snowball" to "Snowball").forEach { (id, lbl) ->
                    val sel = strategy == id
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (sel) SurfaceWhite else Color.Transparent)
                            .clickable { strategy = id }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            lbl,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (sel) InkPrimary else InkSecondary,
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            EstimateSliderRow(
                label = "Base Salary / Year",
                value = grossAnnual,
                range = 50000f..400000f,
                step = 2500f,
                suffix = "/yr",
                valueColor = Color(0xFF34D399),
            ) { grossAnnual = it }
            EstimateSliderRow("Rent / Housing", estRent, 0f..4500f, 50f) { estRent = it }
            EstimateSliderRow("Food & Groceries", estFood, 0f..2000f, 25f) { estFood = it }
            EstimateSliderRow("Utilities & Bills", estUtilities, 0f..600f, 25f) { estUtilities = it }
            EstimateSliderRow("Other Living", estOther, 0f..2000f, 50f) { estOther = it }
            EstimateSliderRow("Cash Savings (4% HYSA)", estSavings, 0f..2500f, 50f) { estSavings = it }
            EstimateSliderRow("Monthly Investing", estInvest, 0f..2500f, 50f) { estInvest = it }
            EstimateSliderRow("One-Time Lump Sum", lumpSum, 0f..15000f, 500f, suffix = "") { lumpSum = it }

            HorizontalDivider(color = BorderHairline, modifier = Modifier.padding(vertical = 10.dp))
            val savedEquityVal = (savedPayoffPlan?.equityShares ?: 0.0) * (savedPayoffPlan?.equitySharePrice ?: 0.0)
            val equityDelta = equityValue - savedEquityVal
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Company Equity", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = InkPrimary)
                val deltaText = if (abs(equityDelta) >= 1.0) "${if (equityDelta > 0) "+" else ""}${fmtMoney(equityDelta)}" else "$0"
                val deltaColor = when {
                    equityDelta > 0.5 -> Color(0xFF34D399)
                    equityDelta < -0.5 -> AlertRed
                    else -> InkSecondary
                }
                Text(
                    deltaText,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = deltaColor,
                )
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = equitySharesText,
                onValueChange = { equitySharesText = it.filter { ch -> ch.isDigit() || ch == '.' } },
                label = { Text("Total Shares") },
                placeholder = { Text("e.g. 10000") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Column(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Value / Share", style = MaterialTheme.typography.bodySmall, color = InkSecondary)
                    Text(
                        "$${"%.2f".format(equitySharePrice)}/sh = ${fmtMoney(equityValue)}",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFFA78BFA),
                    )
                }
                Spacer(Modifier.height(2.dp))
                DaikokuSlider(
                    value = equitySharePrice,
                    range = 0f..250f,
                    step = 0.5f,
                    onChanged = { equitySharePrice = it },
                )
            }

            HorizontalDivider(color = BorderHairline, modifier = Modifier.padding(vertical = 10.dp))
            Text("Custom monthly estimates", style = MaterialTheme.typography.labelSmall, color = InkSecondary)
            Spacer(Modifier.height(6.dp))
            customItems.forEachIndexed { idx, (label, amt) ->
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, style = MaterialTheme.typography.bodySmall, color = InkPrimary, modifier = Modifier.weight(1f))
                    Text("${fmtMoney(amt)}/mo", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                    IconButton(onClick = { customItems = customItems.filterIndexed { i, _ -> i != idx } }, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Remove", tint = InkSecondary, modifier = Modifier.size(14.dp))
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = customName,
                    onValueChange = { customName = it },
                    placeholder = { Text("Label") },
                    singleLine = true,
                    modifier = Modifier.weight(1.3f),
                )
                OutlinedTextField(
                    value = customAmt,
                    onValueChange = { customAmt = it },
                    placeholder = { Text("$/mo") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(0.9f),
                )
                OutlinedButton(onClick = {
                    val v = customAmt.toDoubleOrNull()
                    if (customName.isNotBlank() && v != null && v > 0) {
                        customItems = customItems + (customName.trim() to v)
                        customName = ""
                        customAmt = ""
                    }
                }) { Text("Add") }
            }

            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Return ${expectedReturn.toInt()}% • CPI ${inflationPct}%", style = MaterialTheme.typography.labelSmall, color = InkSecondary)
                OutlinedButton(onClick = { realDollars = !realDollars }) {
                    Text(if (realDollars) "Real Today's $" else "Nominal $", maxLines = 1)
                }
            }
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = {
                    val savedNow = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
                    onSavePlan(
                        SavedPayoffPlan(
                            strategy = strategy,
                            grossAnnual = grossAnnual.toDouble(),
                            extraMonthly = fc.extraDebtMonthly,
                            monthlyDebtBudget = fc.monthlyDebtBudget,
                            estRent = estRent.toDouble(),
                            estUtilities = estUtilities.toDouble(),
                            estFood = estFood.toDouble(),
                            estOtherLiving = estOther.toDouble(),
                            estSavings = estSavings.toDouble(),
                            estInvest = estInvest.toDouble(),
                            equityShares = equityShares,
                            equitySharePrice = equitySharePrice.toDouble(),
                            lumpSum = lumpSum.toDouble(),
                            years = years,
                            expectedReturnPct = expectedReturn.toDouble(),
                            inflationPct = inflationPct.toDouble(),
                            realDollars = realDollars,
                            customItems = customItems.map { CustomEstimateItem(it.first, it.second) },
                            debtFreeDate = fc.debtFreeDate,
                            cardsPaidDate = fc.cardsPaidDate,
                            savedAt = savedNow,
                        ),
                    )
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Save", maxLines = 1)
            }
        }
    }
}

@Composable
private fun EstimateSliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    step: Float,
    suffix: String = "/mo",
    valueColor: Color = InkPrimary,
    onChanged: (Float) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodySmall, color = InkSecondary)
            Text("${fmtMoney(value.toDouble())}$suffix", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = valueColor)
        }
        Spacer(Modifier.height(2.dp))
        DaikokuSlider(
            value = value,
            range = range,
            step = step,
            onChanged = onChanged,
        )
    }
}

@Composable
private fun DaikokuSlider(
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    step: Float,
    onChanged: (Float) -> Unit,
) {
    val span = (range.endInclusive - range.start).coerceAtLeast(1e-5f)
    val fraction = ((value - range.start) / span).coerceIn(0f, 1f)

    fun valueForX(x: Float, widthPx: Float, thumbR: Float): Float {
        val usableW = (widthPx - thumbR * 2f).coerceAtLeast(1f)
        val f = ((x - thumbR) / usableW).coerceIn(0f, 1f)
        val raw = range.start + f * span
        return (round(raw / step) * step).coerceIn(range.start, range.endInclusive)
    }

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(28.dp)
            .pointerInput(range, step) {
                val thumbR = 9.dp.toPx()
                detectTapGestures { offset ->
                    onChanged(valueForX(offset.x, size.width.toFloat(), thumbR))
                }
            }
            .pointerInput(range, step) {
                val thumbR = 9.dp.toPx()
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        onChanged(valueForX(offset.x, size.width.toFloat(), thumbR))
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        onChanged(valueForX(change.position.x, size.width.toFloat(), thumbR))
                    },
                )
            },
    ) {
        val thumbR = 9.dp.toPx()
        val trackH = 5.dp.toPx()
        val cy = size.height / 2f
        val startX = thumbR
        val endX = (size.width - thumbR).coerceAtLeast(startX + 1f)
        val activeX = startX + fraction * (endX - startX)

        // Inactive track (matching desktop native dark range track)
        drawLine(
            color = Color(0xFFCBD5E1).copy(alpha = 0.78f),
            start = Offset(startX, cy),
            end = Offset(endX, cy),
            strokeWidth = trackH,
            cap = StrokeCap.Round,
        )
        // Active fill track (#6B8AFF accent blue)
        if (activeX > startX) {
            drawLine(
                color = BrandGreen,
                start = Offset(startX, cy),
                end = Offset(activeX, cy),
                strokeWidth = trackH,
                cap = StrokeCap.Round,
            )
        }
        // Circular desktop-style thumb: crisp off-white ring + cool slate center
        drawCircle(
            color = Color(0xFFF8FAFC),
            radius = thumbR,
            center = Offset(activeX, cy),
        )
        drawCircle(
            color = Color(0xFF7B859A),
            radius = thumbR - 2.dp.toPx(),
            center = Offset(activeX, cy),
        )
    }
}

private fun shortK(v: Double): String {
    return if (abs(v) >= 1000.0) {
        val sign = if (v < 0) "-" else ""
        "${sign}$${(abs(v) / 1000.0).toInt()}k"
    } else fmtMoney(v)
}

@Composable
private fun GpForecastCanvas(
    tl: List<MobileForecastPoint>,
    events: List<MobileForecastEvent>,
    isDebtMode: Boolean,
) {
    if (tl.size < 2) return
    val mainColor = if (isDebtMode) AlertRed else BrandGreen

    val minY = if (isDebtMode) 0.0 else min(0.0, tl.minOf { it.gpNwLo2 })
    val maxY = if (isDebtMode) max(1000.0, tl.maxOf { it.gpDebtHi2 }) else max(1000.0, max(tl.maxOf { it.gpNwHi2 }, tl.maxOf { it.invP50 }))
    val spanY = (maxY - minY).coerceAtLeast(1000.0)
    val maxM = max(1, tl.last().month)
    val maxMF = maxM.toFloat()

    val eventsByMonth = remember(events) { events.groupBy { it.month } }
    var scrubMonth by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(maxM) {
        scrubMonth = scrubMonth?.coerceIn(0, maxM)
    }

    Column {
        // Fixed-height scrub readout slot — never expands or shifts layout while scrubbing
        val activePt = scrubMonth?.let { m -> tl.getOrNull(m.coerceIn(0, tl.lastIndex)) }
        val activeEvents = activePt?.let { eventsByMonth[it.month].orEmpty() }.orEmpty()
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = Color(0xFF0E1117),
            border = BorderStroke(1.dp, BorderHairline),
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp)
                .height(92.dp),
        ) {
            if (activePt == null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        "Drag or tap chart to inspect monthly debt, net worth & payoff events",
                        style = MaterialTheme.typography.bodySmall,
                        color = InkSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "${activePt.date} • Month ${activePt.month}",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = InkPrimary,
                            maxLines = 1,
                        )
                        Text(
                            "Tap to clear",
                            style = MaterialTheme.typography.labelSmall,
                            color = InkSecondary,
                            maxLines = 1,
                            modifier = Modifier.clickable { scrubMonth = null },
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            "Debt: ${fmtMoney(activePt.gpDebtMean)}",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = AlertRed,
                            maxLines = 1,
                        )
                        Text(
                            "Net Worth: ${fmtMoney(activePt.gpNwMean)}",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (activePt.gpNwMean >= 0) Color(0xFF34D399) else InkPrimary,
                            maxLines = 1,
                        )
                    }
                    // Fixed single-line event slot (always reserves space even when empty)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(20.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        val firstEv = activeEvents.firstOrNull()
                        if (firstEv != null) {
                            val extraCount = activeEvents.size - 1
                            val evLabel = if (extraCount > 0) "${firstEv.label} (+$extraCount more)" else firstEv.label
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(Modifier.size(7.dp).clip(CircleShape).background(firstEv.color))
                                Text(
                                    evLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = firstEv.color,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        } else {
                            Text(
                                " ",
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }

        Box {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(195.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(SurfaceTint)
                    .pointerInput(maxM, isDebtMode) {
                        detectTapGestures { offset ->
                            val padPx = 14.dp.toPx()
                            val usableW = (size.width - padPx * 2f).coerceAtLeast(1f)
                            val frac = ((offset.x - padPx) / usableW).coerceIn(0f, 1f)
                            scrubMonth = (frac * maxMF).roundToInt().coerceIn(0, maxM)
                        }
                    }
                    .pointerInput(maxM, isDebtMode) {
                        detectHorizontalDragGestures(
                            onDragStart = { offset ->
                                val padPx = 14.dp.toPx()
                                val usableW = (size.width - padPx * 2f).coerceAtLeast(1f)
                                val frac = ((offset.x - padPx) / usableW).coerceIn(0f, 1f)
                                scrubMonth = (frac * maxMF).roundToInt().coerceIn(0, maxM)
                            },
                            onHorizontalDrag = { change, _ ->
                                change.consume()
                                val padPx = 14.dp.toPx()
                                val usableW = (size.width - padPx * 2f).coerceAtLeast(1f)
                                val frac = ((change.position.x - padPx) / usableW).coerceIn(0f, 1f)
                                scrubMonth = (frac * maxMF).roundToInt().coerceIn(0, maxM)
                            },
                        )
                    }
                    .padding(14.dp),
            ) {
                val w = size.width
                val h = size.height
                fun xOf(m: Int) = (m / maxMF) * w
                fun yOf(v: Double) = h - (((v - minY) / spanY).toFloat().coerceIn(0f, 1f)) * h

                // Subtle horizontal grid lines
                listOf(0.25f, 0.5f, 0.75f).forEach { frac ->
                    val y = h * frac
                    drawLine(
                        color = BorderHairline.copy(alpha = 0.7f),
                        start = Offset(0f, y),
                        end = Offset(w, y),
                        strokeWidth = 1.5f,
                    )
                }

                // Zero reference line in Net Worth mode
                if (!isDebtMode) {
                    val yZero = yOf(0.0)
                    drawLine(
                        color = Color(0xFF34D399).copy(alpha = 0.55f),
                        start = Offset(0f, yZero),
                        end = Offset(w, yZero),
                        strokeWidth = 2f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f),
                    )
                }

                fun drawBand(hi: (MobileForecastPoint) -> Double, lo: (MobileForecastPoint) -> Double, alpha: Float) {
                    val band = Path().apply {
                        tl.forEachIndexed { i, p ->
                            val x = xOf(p.month)
                            val y = yOf(hi(p))
                            if (i == 0) moveTo(x, y) else lineTo(x, y)
                        }
                        for (i in tl.lastIndex downTo 0) {
                            lineTo(xOf(tl[i].month), yOf(lo(tl[i])))
                        }
                        close()
                    }
                    drawPath(band, color = mainColor.copy(alpha = alpha))
                }

                fun drawCurve(selector: (MobileForecastPoint) -> Double, color: Color, width: Float, dashed: Boolean = false) {
                    val path = Path()
                    tl.forEachIndexed { i, p ->
                        val x = xOf(p.month)
                        val y = yOf(selector(p))
                        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    drawPath(
                        path,
                        color = color,
                        style = Stroke(
                            width = width,
                            cap = StrokeCap.Round,
                            pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(9f, 7f), 0f) else null,
                        ),
                    )
                }

                if (isDebtMode) {
                    drawBand({ it.gpDebtHi2 }, { it.gpDebtLo1 }, 0.13f)
                    drawBand({ it.gpDebtHi1 }, { it.gpDebtLo1 }, 0.25f)
                    drawCurve({ it.gpDebtMean }, mainColor, 6f)
                } else {
                    drawBand({ it.gpNwHi2 }, { it.gpNwLo2 }, 0.13f)
                    drawBand({ it.gpNwHi1 }, { it.gpNwLo1 }, 0.25f)
                    drawCurve({ it.invP50 }, Color(0xFF34D399).copy(alpha = 0.75f), 3.5f, dashed = true)
                    drawCurve({ it.gpNwMean }, mainColor, 6f)
                }

                // Default payoff & milestone event markers directly on the GP curve (matching Desktop)
                eventsByMonth.forEach { (month, evList) ->
                    val pt = tl.getOrNull(month) ?: return@forEach
                    val cx = xOf(month)
                    val cy = yOf(if (isDebtMode) pt.gpDebtMean else pt.gpNwMean)
                    val markerColor = evList.last().color
                    val isSelected = scrubMonth == month
                    drawCircle(
                        color = Color(0xFF0E1117),
                        radius = if (isSelected) 13f else 9.5f,
                        center = Offset(cx, cy),
                    )
                    drawCircle(
                        color = markerColor,
                        radius = if (isSelected) 9f else 6.2f,
                        center = Offset(cx, cy),
                    )
                }

                // Vertical dashed scrub crosshair + focus dot
                activePt?.let { pt ->
                    val sx = xOf(pt.month)
                    val sy = yOf(if (isDebtMode) pt.gpDebtMean else pt.gpNwMean)
                    drawLine(
                        color = InkPrimary.copy(alpha = 0.45f),
                        start = Offset(sx, 0f),
                        end = Offset(sx, h),
                        strokeWidth = 2f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f),
                    )
                    drawCircle(
                        color = Color(0xFF0E1117),
                        radius = 12f,
                        center = Offset(sx, sy),
                    )
                    drawCircle(
                        color = mainColor,
                        radius = 8f,
                        center = Offset(sx, sy),
                    )
                }
            }
            // Top-left & bottom-left subtle scale indicators
            Text(
                shortK(maxY),
                style = MaterialTheme.typography.labelSmall,
                color = InkSecondary.copy(alpha = 0.8f),
                modifier = Modifier.align(Alignment.TopStart).padding(start = 10.dp, top = 6.dp),
            )
            Text(
                shortK(minY),
                style = MaterialTheme.typography.labelSmall,
                color = InkSecondary.copy(alpha = 0.8f),
                modifier = Modifier.align(Alignment.BottomStart).padding(start = 10.dp, bottom = 6.dp),
            )
        }
        Spacer(Modifier.height(6.dp))
        val totalYrs = max(1, tl.last().month / 12)
        val midLabel = if (totalYrs % 2 == 0) "Yr ${totalYrs / 2}" else "Yr ${totalYrs / 2}.5"
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Now", style = MaterialTheme.typography.labelSmall, color = InkSecondary)
            Text(midLabel, style = MaterialTheme.typography.labelSmall, color = InkSecondary)
            Text("Yr $totalYrs", style = MaterialTheme.typography.labelSmall, color = InkSecondary)
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            FanLegend("GP Mean μ(t)", mainColor)
            FanLegend("±1σ/±2σ", mainColor.copy(alpha = 0.45f))
            FanLegend("Events", Color(0xFF34D399))
        }
    }
}

@Composable
private fun FanLegend(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(5.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = InkSecondary)
    }
}

@Composable
private fun PayoffAccountRow(
    a: MobileAccountPayoff,
    maxMo: Int,
    onDeleteDebt: ((Long) -> Unit)?,
) {
    val frac = ((a.paidOffMonth ?: maxMo).toFloat() / maxMo).coerceIn(0.06f, 1f)
    val isTarget = a.monthlyPayNow > a.minPayment + 1.0
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(a.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = InkPrimary)
                Text(
                    "${fmtMoney(a.initialBalance, 2)} • ${"%.2f".format(a.apr)}% APR",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (a.apr >= 20.0) AlertRed else InkSecondary,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(a.paidOffDate, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = Color(0xFF34D399))
                if (onDeleteDebt != null) {
                    IconButton(onClick = { onDeleteDebt(a.id) }, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = "Delete", tint = InkSecondary, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                "Pay ${fmtMoney(a.monthlyPayNow)}/mo${if (isTarget) " (target)" else " (min)"}",
                style = MaterialTheme.typography.bodySmall,
                color = if (isTarget) BrandGreen else InkSecondary,
                fontWeight = if (isTarget) FontWeight.SemiBold else FontWeight.Normal,
            )
            Text(
                "${a.paidOffMonth ?: "—"} mo • ${fmtMoney(a.totalInterest)} interest",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFFFBBF24),
            )
        }
        Spacer(Modifier.height(6.dp))
        LinearProgressIndicator(
            progress = { frac },
            modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(RoundedCornerShape(99.dp)),
            color = if (a.apr >= 20.0) AlertRed else BrandGreen,
            trackColor = SurfaceTint,
        )
    }
}
