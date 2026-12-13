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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.budgetpilot.app.data.DashboardSnapshot
import com.budgetpilot.app.data.SavedPayoffPlan
import com.budgetpilot.app.data.SpendingAnalyticsResult
import com.budgetpilot.app.ui.theme.AlertRed
import com.budgetpilot.app.ui.theme.BorderHairline
import com.budgetpilot.app.ui.theme.BrandGreen
import com.budgetpilot.app.ui.theme.InkPrimary
import com.budgetpilot.app.ui.theme.InkSecondary
import com.budgetpilot.app.ui.theme.SurfaceTint
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

@Composable
fun OverviewScreen(
    snap: DashboardSnapshot,
    savedPayoffPlan: SavedPayoffPlan? = null,
    isBusy: Boolean,
    onGenerateSummary: () -> Unit,
    onSpeakText: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onJumpToTab: (Int) -> Unit,
) {
    val an = snap.analytics
    val dc = snap.debtComparison
    val totalInv = snap.investments.sumOf { it.balance }
    val equityShares = (savedPayoffPlan?.equityShares ?: 0.0).coerceAtLeast(0.0)
    val equityPrice = (savedPayoffPlan?.equitySharePrice ?: 0.0).coerceAtLeast(0.0)
    val equityVal = equityShares * equityPrice
    val netWorth = totalInv + equityVal - dc.totalDebt
    val mtdSpend = an.categoryForecasts.sumOf { it.actualMtd }
    val budgetFrac = if (an.totalMonthlyBudget > 0) (mtdSpend / an.totalMonthlyBudget).toFloat().coerceIn(0f, 1f) else 0f

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item { Spacer(Modifier.height(4.dp)) }

        // 1. Calm Daily Pulse Card
        item {
            SectionCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Safe today", style = MaterialTheme.typography.titleSmall, color = InkSecondary)
                    StatusPill("${fmtMoney(an.todaySpend, 2)} spent today")
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    fmtMoney(an.dailySafeToSpend, 0),
                    fontSize = 42.sp,
                    fontWeight = FontWeight.Bold,
                    color = InkPrimary,
                    letterSpacing = (-1.0).sp,
                )
                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Month spend ${fmtMoney(mtdSpend)}", style = MaterialTheme.typography.labelSmall, color = InkSecondary)
                    Text("Budget ${fmtMoney(an.totalMonthlyBudget)}", style = MaterialTheme.typography.labelSmall, color = InkSecondary)
                }
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { budgetFrac },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(99.dp)),
                    color = if (budgetFrac > 0.95f) AlertRed else BrandGreen,
                    trackColor = SurfaceTint,
                )

                Spacer(Modifier.height(14.dp))
                CumulativeSpendCanvas(an = an)

                Spacer(Modifier.height(16.dp))
                HorizontalDivider(color = BorderHairline)
                Spacer(Modifier.height(14.dp))

                Row(Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f).clickable { onJumpToTab(2) }) {
                        Text("Net worth", style = MaterialTheme.typography.labelSmall, color = InkSecondary)
                        Spacer(Modifier.height(3.dp))
                        Text(fmtMoney(netWorth), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = InkPrimary)
                    }
                    Column(Modifier.weight(1f).clickable { onJumpToTab(2) }) {
                        Text("Total debt", style = MaterialTheme.typography.labelSmall, color = InkSecondary)
                        Spacer(Modifier.height(3.dp))
                        Text(fmtMoney(dc.totalDebt), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = AlertRed)
                    }
                    Column(Modifier.weight(1f).clickable { onJumpToTab(2) }) {
                        Text("Investments", style = MaterialTheme.typography.labelSmall, color = InkSecondary)
                        Spacer(Modifier.height(3.dp))
                        Text(fmtMoney(totalInv), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF34D399))
                    }
                }
            }
        }

        // 2. Daily Briefing Card
        item {
            val latest = snap.dailySummaries.firstOrNull()
            val lines = latest?.content
                ?.split("\n")
                ?.map { it.trim() }
                ?.filter { it.isNotBlank() && !it.startsWith("(") && !it.startsWith("*(") }
                ?: emptyList()

            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Daily Briefing", style = MaterialTheme.typography.titleMedium, color = InkPrimary)
                    Row {
                        if (latest != null) {
                            IconButton(onClick = { onSpeakText(latest.content) }) {
                                Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = "Speak", tint = InkSecondary)
                            }
                        }
                        IconButton(onClick = onGenerateSummary, enabled = !isBusy) {
                            Icon(Icons.Default.Refresh, contentDescription = "Refresh", tint = BrandGreen)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                if (lines.isEmpty()) {
                    Text(
                        "Tap refresh for today's 3-line financial briefing.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = InkSecondary,
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        lines.take(4).forEach { line ->
                            Text(
                                text = line.replace("**", ""),
                                fontSize = 15.sp,
                                lineHeight = 22.sp,
                                color = InkPrimary,
                            )
                        }
                    }
                }
            }
        }

        // 3. Clean Expandable Accounts Card
        item {
            val cards = snap.debts.filter { it.category.equals("Credit Card", ignoreCase = true) }
            val loans = snap.debts.filter { it.category.equals("Student Loan", ignoreCase = true) }
            val miscDebts = snap.debts.filter {
                !it.category.equals("Credit Card", ignoreCase = true) &&
                    !it.category.equals("Student Loan", ignoreCase = true)
            }
            val cardsTotal = cards.sumOf { it.balance }
            val loansTotal = loans.sumOf { it.balance }
            val miscTotal = miscDebts.sumOf { it.balance }
            var expCards by remember { mutableStateOf(false) }
            var expLoans by remember { mutableStateOf(false) }
            var expMisc by remember { mutableStateOf(false) }
            var expInv by remember { mutableStateOf(false) }

            SectionCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Accounts", style = MaterialTheme.typography.titleMedium, color = InkPrimary)
                    Text(
                        "Manage",
                        style = MaterialTheme.typography.labelMedium,
                        color = BrandGreen,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable { onOpenSettings() },
                    )
                }
                Spacer(Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth().clickable { expCards = !expCards }.padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Credit Cards", style = MaterialTheme.typography.bodyMedium)
                    Text("${fmtMoney(cardsTotal)}  ${if (expCards) "▴" else "▾"}", fontWeight = FontWeight.SemiBold, color = AlertRed)
                }
                AnimatedVisibility(visible = expCards) {
                    Column(Modifier.padding(start = 10.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        cards.forEach { c ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(c.name, style = MaterialTheme.typography.bodySmall, color = InkSecondary)
                                Text(fmtMoney(c.balance), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
                HorizontalDivider(color = BorderHairline)

                Row(
                    modifier = Modifier.fillMaxWidth().clickable { expLoans = !expLoans }.padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Student Loans", style = MaterialTheme.typography.bodyMedium)
                    Text("${fmtMoney(loansTotal)}  ${if (expLoans) "▴" else "▾"}", fontWeight = FontWeight.SemiBold)
                }
                AnimatedVisibility(visible = expLoans) {
                    Column(Modifier.padding(start = 10.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        loans.forEach { l ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(l.name, style = MaterialTheme.typography.bodySmall, color = InkSecondary)
                                Text(fmtMoney(l.balance), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
                HorizontalDivider(color = BorderHairline)

                if (miscDebts.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { expMisc = !expMisc }.padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Miscellaneous", style = MaterialTheme.typography.bodyMedium)
                        Text("${fmtMoney(miscTotal)}  ${if (expMisc) "▴" else "▾"}", fontWeight = FontWeight.SemiBold, color = Color(0xFFFBBF24))
                    }
                    AnimatedVisibility(visible = expMisc) {
                        Column(Modifier.padding(start = 10.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            miscDebts.forEach { m ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(m.name, style = MaterialTheme.typography.bodySmall, color = InkSecondary, modifier = Modifier.weight(1f))
                                    Text(fmtMoney(m.balance), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = BorderHairline)
                }

                Row(
                    modifier = Modifier.fillMaxWidth().clickable { expInv = !expInv }.padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Investments", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        if (snap.investments.isEmpty()) "Add +" else "${fmtMoney(totalInv)}  ${if (expInv) "▴" else "▾"}",
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFF34D399),
                    )
                }
                AnimatedVisibility(visible = expInv && snap.investments.isNotEmpty()) {
                    Column(Modifier.padding(start = 10.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        snap.investments.forEach { inv ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(inv.accountName, style = MaterialTheme.typography.bodySmall, color = InkSecondary, modifier = Modifier.weight(1f))
                                Text(fmtMoney(inv.balance), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
                if (equityVal > 0.0) {
                    HorizontalDivider(color = BorderHairline)
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { onJumpToTab(2) }.padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column {
                            Text("Company Equity", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "${"%,.0f".format(equityShares)} sh @ $${"%.2f".format(equityPrice)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = InkSecondary,
                            )
                        }
                        Text(fmtMoney(equityVal), fontWeight = FontWeight.SemiBold, color = Color(0xFFA78BFA))
                    }
                }
            }
        }

        item { Spacer(Modifier.height(84.dp)) }
    }
}

private data class CumDayPoint(
    val day: Int,
    val dateLabel: String,
    val daily: Double,
    val cum: Double,
)

private fun ordinalDay(d: Int): String = when {
    d % 100 in 11..13 -> "${d}th"
    d % 10 == 1 -> "${d}st"
    d % 10 == 2 -> "${d}nd"
    d % 10 == 3 -> "${d}rd"
    else -> "${d}th"
}

@Composable
private fun CumulativeSpendCanvas(an: SpendingAnalyticsResult) {
    val today = remember(an.asOf) {
        runCatching { LocalDate.parse(an.asOf) }.getOrElse { LocalDate.now() }
    }
    val ymPrefix = remember(today) { "%04d-%02d".format(today.year, today.monthValue) }
    val monthFmt = remember { DateTimeFormatter.ofPattern("MMM d") }
    val daysInMonth = max(28, an.daysInMonth)
    val dayNow = an.dayOfMonth.coerceIn(1, daysInMonth)
    val budget = an.totalMonthlyBudget.coerceAtLeast(1.0)

    val points = remember(an.dailySeries, ymPrefix, dayNow) {
        val byDay = mutableMapOf<Int, Double>()
        an.dailySeries.forEach { pt ->
            if (pt.date.startsWith(ymPrefix)) {
                val d = pt.date.takeLast(2).toIntOrNull()
                if (d != null && d in 1..daysInMonth) {
                    byDay[d] = (byDay[d] ?: 0.0) + pt.total
                }
            }
        }
        var acc = 0.0
        (1..dayNow).map { d ->
            val v = byDay[d] ?: 0.0
            acc += v
            val lbl = runCatching { today.withDayOfMonth(d).format(monthFmt) }.getOrElse { ordinalDay(d) }
            CumDayPoint(day = d, dateLabel = lbl, daily = v, cum = acc)
        }
    }

    if (points.isEmpty()) return

    val maxY = max(budget, points.last().cum) * 1.12
    var scrubIdx by remember(points.size) { mutableStateOf<Int?>(null) }
    val activePt = scrubIdx?.let { points.getOrNull(it.coerceIn(0, points.lastIndex)) }

    Column {
        // Fixed-height scrub readout slot — never shifts layout when tapping/dragging
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = Color(0xFF0E1117),
            border = BorderStroke(1.dp, BorderHairline),
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 6.dp)
                .height(48.dp),
        ) {
            if (activePt == null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 10.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        "Drag or tap chart to inspect daily cumulative spend",
                        style = MaterialTheme.typography.labelSmall,
                        color = InkSecondary,
                        maxLines = 1,
                    )
                }
            } else {
                val remaining = budget - activePt.cum
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(
                            activePt.dateLabel,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = InkPrimary,
                            maxLines = 1,
                        )
                        Text(
                            "Day ${fmtMoney(activePt.daily, 2)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = InkSecondary,
                            maxLines = 1,
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            "MTD ${fmtMoney(activePt.cum)}",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = BrandGreen,
                            maxLines = 1,
                        )
                        Text(
                            if (remaining >= 0) "${fmtMoney(remaining)} left" else "${fmtMoney(abs(remaining))} over",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (remaining >= 0) Color(0xFF34D399) else AlertRed,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        Box {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(115.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(SurfaceTint)
                    .pointerInput(points.size, daysInMonth) {
                        detectTapGestures { offset ->
                            val padPx = 12.dp.toPx()
                            val usableW = (size.width - padPx * 2f).coerceAtLeast(1f)
                            val frac = ((offset.x - padPx) / usableW).coerceIn(0f, 1f)
                            val dayTarget = 1 + (frac * (daysInMonth - 1)).roundToInt()
                            scrubIdx = (dayTarget - 1).coerceIn(0, points.lastIndex)
                        }
                    }
                    .pointerInput(points.size, daysInMonth) {
                        detectHorizontalDragGestures(
                            onDragStart = { offset ->
                                val padPx = 12.dp.toPx()
                                val usableW = (size.width - padPx * 2f).coerceAtLeast(1f)
                                val frac = ((offset.x - padPx) / usableW).coerceIn(0f, 1f)
                                val dayTarget = 1 + (frac * (daysInMonth - 1)).roundToInt()
                                scrubIdx = (dayTarget - 1).coerceIn(0, points.lastIndex)
                            },
                            onHorizontalDrag = { change, _ ->
                                change.consume()
                                val padPx = 12.dp.toPx()
                                val usableW = (size.width - padPx * 2f).coerceAtLeast(1f)
                                val frac = ((change.position.x - padPx) / usableW).coerceIn(0f, 1f)
                                val dayTarget = 1 + (frac * (daysInMonth - 1)).roundToInt()
                                scrubIdx = (dayTarget - 1).coerceIn(0, points.lastIndex)
                            },
                        )
                    }
                    .padding(horizontal = 12.dp, vertical = 12.dp),
            ) {
                val w = size.width
                val h = size.height
                fun xOf(day: Int) = ((day - 1).toFloat() / max(1, daysInMonth - 1).toFloat()) * w
                fun yOf(v: Double) = h - ((v / maxY).toFloat().coerceIn(0f, 1f)) * h

                // Baseline
                drawLine(
                    color = BorderHairline,
                    start = Offset(0f, h),
                    end = Offset(w, h),
                    strokeWidth = 1.5f,
                )

                // Dashed monthly budget line
                val yBudg = yOf(budget)
                drawLine(
                    color = InkSecondary.copy(alpha = 0.45f),
                    start = Offset(0f, yBudg),
                    end = Offset(w, yBudg),
                    strokeWidth = 2f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f),
                )

                // Cumulative spend area & curve
                val linePath = Path()
                val areaPath = Path()
                points.forEachIndexed { i, p ->
                    val x = xOf(p.day)
                    val y = yOf(p.cum)
                    if (i == 0) {
                        linePath.moveTo(x, y)
                        areaPath.moveTo(x, h)
                        areaPath.lineTo(x, y)
                    } else {
                        linePath.lineTo(x, y)
                        areaPath.lineTo(x, y)
                    }
                }
                areaPath.lineTo(xOf(points.last().day), h)
                areaPath.close()

                drawPath(
                    path = areaPath,
                    brush = Brush.verticalGradient(
                        colors = listOf(BrandGreen.copy(alpha = 0.28f), BrandGreen.copy(alpha = 0.03f)),
                    ),
                )
                drawPath(
                    path = linePath,
                    color = BrandGreen,
                    style = Stroke(width = 5f, cap = StrokeCap.Round),
                )

                // Current-day marker dot
                val lastPt = points.last()
                val lx = xOf(lastPt.day)
                val ly = yOf(lastPt.cum)
                drawCircle(color = BrandGreen, radius = 9f, center = Offset(lx, ly))
                drawCircle(color = Color(0xFF0E1117), radius = 4.5f, center = Offset(lx, ly))

                // Scrub crosshair + dot
                activePt?.let { pt ->
                    val sx = xOf(pt.day)
                    val sy = yOf(pt.cum)
                    drawLine(
                        color = InkPrimary.copy(alpha = 0.45f),
                        start = Offset(sx, 0f),
                        end = Offset(sx, h),
                        strokeWidth = 2f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f),
                    )
                    drawCircle(color = Color(0xFF0E1117), radius = 11f, center = Offset(sx, sy))
                    drawCircle(color = BrandGreen, radius = 7f, center = Offset(sx, sy))
                }
            }
            Text(
                fmtMoney(budget),
                style = MaterialTheme.typography.labelSmall,
                color = InkSecondary.copy(alpha = 0.85f),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = 10.dp, top = 4.dp),
            )
        }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("1st", style = MaterialTheme.typography.labelSmall, color = InkSecondary)
            Text("16th", style = MaterialTheme.typography.labelSmall, color = InkSecondary)
            Text(ordinalDay(daysInMonth), style = MaterialTheme.typography.labelSmall, color = InkSecondary)
        }
    }
}
