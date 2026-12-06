package com.budgetpilot.app.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.budgetpilot.app.data.DailySpendPoint
import com.budgetpilot.app.ui.theme.BorderHairline
import com.budgetpilot.app.ui.theme.BrandGreen
import com.budgetpilot.app.ui.theme.InkPrimary
import com.budgetpilot.app.ui.theme.InkSecondary
import com.budgetpilot.app.ui.theme.SurfaceTint
import com.budgetpilot.app.ui.theme.SurfaceWhite
import java.time.DayOfWeek
import java.time.LocalDate
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

object ChartPalette {
    val slices = listOf(
        Color(0xFF4F46E5), // Indigo
        Color(0xFF0D9488), // Teal
        Color(0xFF0284C7), // Sky
        Color(0xFFD97706), // Amber
        Color(0xFF7C3AED), // Violet
        Color(0xFFF43F5E), // Soft Coral
        Color(0xFF10B981), // Emerald
        Color(0xFF64748B), // Slate
    )
    val indigo = Color(0xFF4F46E5)
    val teal = Color(0xFF0D9488)
    val amber = Color(0xFFD97706)
    val coral = Color(0xFFF43F5E)
    val slate = Color(0xFF94A3B8)
}

data class DonutSlice(
    val label: String,
    val value: Double,
    val color: Color,
)

/** Clean modern Donut / Pie chart with center metric and structured breakdown legend. */
@Composable
fun SpendingDonutChart(
    slices: List<DonutSlice>,
    centerLabel: String,
    centerValue: String,
    modifier: Modifier = Modifier,
) {
    val clean = slices.filter { it.value > 0.01 }.sortedByDescending { it.value }
    val total = clean.sumOf { it.value }
    if (total <= 0.01) {
        Text("No data yet.", style = MaterialTheme.typography.bodySmall, color = InkSecondary)
        return
    }

    // Group tail into "Other" if > 6 slices
    val displaySlices = if (clean.size > 6) {
        val top5 = clean.take(5)
        val rest = clean.drop(5).sumOf { it.value }
        top5 + DonutSlice("Other", rest, ChartPalette.slate)
    } else {
        clean
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Box(
            modifier = Modifier.size(136.dp),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.size(136.dp)) {
                val stroke = 22.dp.toPx()
                val inset = stroke / 2f + 2f
                val arcSize = Size(size.width - inset * 2f, size.height - inset * 2f)
                val topLeft = Offset(inset, inset)
                val gapDeg = if (displaySlices.size > 1) 3.5f else 0f

                var startDeg = -90f
                displaySlices.forEach { s ->
                    val rawSweep = ((s.value / total) * 360.0).toFloat()
                    val sweep = (rawSweep - gapDeg).coerceAtLeast(1.5f)
                    drawArc(
                        color = s.color,
                        startAngle = startDeg + gapDeg / 2f,
                        sweepAngle = sweep,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = stroke, cap = StrokeCap.Butt),
                    )
                    startDeg += rawSweep
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    centerValue,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = InkPrimary,
                    letterSpacing = (-0.5).sp,
                )
                Text(
                    centerLabel,
                    fontSize = 11.sp,
                    color = InkSecondary,
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            displaySlices.forEach { s ->
                val pct = ((s.value / total) * 100.0).roundToInt()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(9.dp).clip(CircleShape).background(s.color))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        s.label,
                        style = MaterialTheme.typography.bodySmall,
                        color = InkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "${fmtMoney(s.value)} · $pct%",
                        style = MaterialTheme.typography.labelSmall,
                        color = InkSecondary,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    }
}

/**
 * Gaussian (Normal) Distribution of Daily Spending:
 * - Empirical histogram bars (binned)
 * - Analytical Gaussian bell curve N(μ, σ²) with ±1σ shaded confidence band
 * - Mean (μ) dashed marker + Today's spend marker & z-score
 */
@Composable
fun GaussianSpendDistributionChart(
    series: List<DailySpendPoint>,
    todaySpend: Double,
    modifier: Modifier = Modifier,
) {
    val values = series.map { it.total }.filter { it >= 0.0 }
    if (values.size < 3) {
        Text("Need at least 3 days of spending to fit a Gaussian distribution.", style = MaterialTheme.typography.bodySmall, color = InkSecondary)
        return
    }

    val mean = values.average()
    val variance = values.sumOf { (it - mean).pow(2) } / values.size
    val stdDev = sqrt(variance).coerceAtLeast(1.0)
    val zToday = (todaySpend - mean) / stdDev
    val maxVal = max(values.maxOrNull() ?: 50.0, max(mean + 2.8 * stdDev, todaySpend * 1.05)).coerceAtLeast(20.0)
    val minVal = 0.0
    val span = (maxVal - minVal).coerceAtLeast(1.0)

    // 12-bin empirical histogram normalized to PDF scale
    val binCount = 12
    val binWidth = span / binCount
    val counts = IntArray(binCount)
    values.forEach { v ->
        val idx = ((v - minVal) / binWidth).toInt().coerceIn(0, binCount - 1)
        counts[idx]++
    }
    val histDensities = counts.map { c -> c.toDouble() / (values.size * binWidth) }
    val gaussPeak = 1.0 / (stdDev * sqrt(2.0 * PI))
    val maxDensity = max(gaussPeak, histDensities.maxOrNull() ?: 0.0).coerceAtLeast(1e-6)

    val todayColor = when {
        zToday > 1.0 -> ChartPalette.coral
        zToday < -0.25 -> ChartPalette.teal
        else -> ChartPalette.indigo
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(165.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(SurfaceTint)
                .padding(horizontal = 12.dp, vertical = 14.dp),
        ) {
            val w = size.width
            val h = size.height
            val baseH = h - 4f

            fun xFor(v: Double): Float = (((v - minVal) / span).toFloat().coerceIn(0f, 1f)) * w
            fun yFor(density: Double): Float = baseH - ((density / (maxDensity * 1.12)).toFloat().coerceIn(0f, 1f)) * (baseH - 8f)

            // 1. ±1σ shaded band (68% of days)
            val xSigmaLo = xFor(max(0.0, mean - stdDev))
            val xSigmaHi = xFor(mean + stdDev)
            drawRect(
                color = ChartPalette.indigo.copy(alpha = 0.08f),
                topLeft = Offset(xSigmaLo, 4f),
                size = Size((xSigmaHi - xSigmaLo).coerceAtLeast(1f), baseH - 4f),
            )

            // 2. Empirical histogram bars
            val slotW = w / binCount
            histDensities.forEachIndexed { idx, dens ->
                if (dens > 0.0) {
                    val topY = yFor(dens)
                    drawRoundRect(
                        color = ChartPalette.slate.copy(alpha = 0.34f),
                        topLeft = Offset(idx * slotW + 2f, topY),
                        size = Size((slotW - 4f).coerceAtLeast(2f), (baseH - topY).coerceAtLeast(2f)),
                        cornerRadius = CornerRadius(4f, 4f),
                    )
                }
            }

            // 3. Smooth Gaussian bell curve + soft vertical gradient fill
            val steps = 64
            val curvePath = Path()
            val fillPath = Path()
            for (i in 0..steps) {
                val frac = i.toDouble() / steps
                val xv = minVal + frac * span
                val pdf = (1.0 / (stdDev * sqrt(2.0 * PI))) * exp(-0.5 * ((xv - mean) / stdDev).pow(2))
                val px = (frac.toFloat()) * w
                val py = yFor(pdf)
                if (i == 0) {
                    curvePath.moveTo(px, py)
                    fillPath.moveTo(px, baseH)
                    fillPath.lineTo(px, py)
                } else {
                    curvePath.lineTo(px, py)
                    fillPath.lineTo(px, py)
                }
            }
            fillPath.lineTo(w, baseH)
            fillPath.close()

            drawPath(
                path = fillPath,
                brush = Brush.verticalGradient(
                    colors = listOf(ChartPalette.indigo.copy(alpha = 0.24f), ChartPalette.indigo.copy(alpha = 0.02f)),
                    startY = 0f,
                    endY = baseH,
                ),
            )
            drawPath(
                path = curvePath,
                color = ChartPalette.indigo,
                style = Stroke(width = 5f, cap = StrokeCap.Round),
            )

            // 4. Mean (μ) vertical dashed line
            val xMean = xFor(mean)
            drawLine(
                color = ChartPalette.indigo.copy(alpha = 0.65f),
                start = Offset(xMean, 6f),
                end = Offset(xMean, baseH),
                strokeWidth = 3f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f),
            )

            // 5. Today's spend pin on the curve
            val xToday = xFor(todaySpend)
            val pdfToday = (1.0 / (stdDev * sqrt(2.0 * PI))) * exp(-0.5 * ((todaySpend - mean) / stdDev).pow(2))
            val yToday = yFor(pdfToday)
            drawLine(
                color = todayColor.copy(alpha = 0.85f),
                start = Offset(xToday, yToday),
                end = Offset(xToday, baseH),
                strokeWidth = 3.5f,
            )
            drawCircle(color = SurfaceWhite, radius = 9f, center = Offset(xToday, yToday))
            drawCircle(color = todayColor, radius = 6f, center = Offset(xToday, yToday))

            // Baseline
            drawLine(BorderHairline, Offset(0f, baseH), Offset(w, baseH), strokeWidth = 2f)
        }

        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Text("Mean (μ)", style = MaterialTheme.typography.labelSmall, color = InkSecondary)
                Text("${fmtMoney(mean)}/d", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = InkPrimary)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Std Dev (σ)", style = MaterialTheme.typography.labelSmall, color = InkSecondary)
                Text("±${fmtMoney(stdDev)}", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = InkPrimary)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("Today (z-score)", style = MaterialTheme.typography.labelSmall, color = InkSecondary)
                val zStr = if (zToday >= 0) "+${"%.1f".format(zToday)}σ" else "${"%.1f".format(zToday)}σ"
                Text("${fmtMoney(todaySpend)} ($zStr)", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = todayColor)
            }
        }
    }
}

/**
 * Interactive Multi-Layer Time Series Chart:
 * Mode 0: Daily Spend Bars + 7-Day Rolling Moving Average + Daily Limit line
 * Mode 1: Cumulative Month-to-Date Spend Curve vs Linear Monthly Budget Pace
 */
@Composable
fun CashFlowTimeSeriesChart(
    series: List<DailySpendPoint>,
    dailySafeLimit: Double,
    monthlyBudget: Double,
    modifier: Modifier = Modifier,
) {
    if (series.isEmpty()) return
    var mode by remember { mutableIntStateOf(0) } // 0 = Daily + 7d MA, 1 = Cumulative Pace

    Column(modifier = modifier.fillMaxWidth()) {
        // Compact segmented toggle
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(SurfaceTint)
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            listOf("Daily & 7d Avg", "Cumulative Pace").forEachIndexed { idx, label ->
                val selected = mode == idx
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) SurfaceWhite else Color.Transparent)
                        .clickable { mode = idx }
                        .padding(vertical = 7.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) InkPrimary else InkSecondary,
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        if (mode == 0) {
            // Daily bars + 7-day rolling moving average
            val recent = series.takeLast(30)
            val rolling = recent.indices.map { i ->
                val from = max(0, i - 6)
                recent.subList(from, i + 1).map { it.total }.average()
            }
            val maxY = max(
                25.0,
                max(recent.maxOf { it.total }, max(rolling.maxOrNull() ?: 0.0, dailySafeLimit * 1.15)),
            ).toFloat()

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(155.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(SurfaceTint)
                    .padding(horizontal = 10.dp, vertical = 14.dp),
            ) {
                val w = size.width
                val h = size.height
                val slot = w / recent.size.coerceAtLeast(1)
                val barW = (slot * 0.62f).coerceAtLeast(3f)

                // Horizontal faint grid
                listOf(0.5f, 1f).forEach { frac ->
                    val gy = h * (1f - frac)
                    drawLine(BorderHairline, Offset(0f, gy), Offset(w, gy), strokeWidth = 1.5f)
                }

                // Daily spend bars
                recent.forEachIndexed { idx, pt ->
                    val barH = ((pt.total.toFloat() / maxY) * h).coerceAtLeast(2f)
                    val x = idx * slot + (slot - barW) / 2f
                    val y = h - barH
                    drawRoundRect(
                        color = if (pt.isWeekend) ChartPalette.indigo.copy(alpha = 0.55f) else ChartPalette.slate.copy(alpha = 0.45f),
                        topLeft = Offset(x, y),
                        size = Size(barW, barH),
                        cornerRadius = CornerRadius(4f, 4f),
                    )
                }

                // Daily Safe-to-Spend threshold dashed line
                if (dailySafeLimit > 0.0) {
                    val limitY = h - ((dailySafeLimit.toFloat() / maxY) * h).coerceIn(0f, h)
                    drawLine(
                        color = ChartPalette.coral.copy(alpha = 0.7f),
                        start = Offset(0f, limitY),
                        end = Offset(w, limitY),
                        strokeWidth = 2.5f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f),
                    )
                }

                // 7-day rolling moving average line
                if (rolling.size >= 2) {
                    val maPath = Path()
                    rolling.forEachIndexed { idx, v ->
                        val cx = idx * slot + slot / 2f
                        val cy = h - ((v.toFloat() / maxY) * h).coerceIn(0f, h)
                        if (idx == 0) maPath.moveTo(cx, cy) else maPath.lineTo(cx, cy)
                    }
                    drawPath(maPath, color = ChartPalette.teal, style = Stroke(width = 5f, cap = StrokeCap.Round))
                }
            }

            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                MiniLegend("7d avg", ChartPalette.teal)
                MiniLegend("Weekend", ChartPalette.indigo)
                MiniLegend("Limit", ChartPalette.coral)
                Spacer(Modifier.weight(1f))
                Text("Peak ${fmtMoney(maxY.toDouble())}", style = MaterialTheme.typography.labelSmall, color = InkSecondary)
            }
        } else {
            // Cumulative MTD spend vs linear monthly budget pace
            val today = LocalDate.now()
            val monthPrefix = today.toString().take(7)
            val mtdPoints = series.filter { it.date.startsWith(monthPrefix) }
            val activePoints = if (mtdPoints.size >= 2) mtdPoints else series.takeLast(14)

            val cumulative = mutableListOf<Double>()
            var acc = 0.0
            activePoints.forEach {
                acc += it.total
                cumulative += acc
            }
            val daysInMonth = today.lengthOfMonth().coerceAtLeast(28)
            val paceAtEnd = if (monthlyBudget > 0) (monthlyBudget / daysInMonth) * activePoints.size else acc
            val maxY = max(100.0, max(acc, paceAtEnd) * 1.12).toFloat()

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(155.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(SurfaceTint)
                    .padding(horizontal = 12.dp, vertical = 14.dp),
            ) {
                val w = size.width
                val h = size.height
                val n = max(1, cumulative.size - 1)

                // Dashed target pace line (from 0 -> paceAtEnd)
                val paceEndY = h - ((paceAtEnd.toFloat() / maxY) * h).coerceIn(0f, h)
                drawLine(
                    color = ChartPalette.slate,
                    start = Offset(0f, h),
                    end = Offset(w, paceEndY),
                    strokeWidth = 3f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f),
                )

                // Cumulative spend area & line
                val overPace = acc > paceAtEnd
                val lineColor = if (overPace) ChartPalette.coral else ChartPalette.indigo
                val path = Path()
                val fill = Path()
                cumulative.forEachIndexed { idx, v ->
                    val px = (idx.toFloat() / n) * w
                    val py = h - ((v.toFloat() / maxY) * h).coerceIn(0f, h)
                    if (idx == 0) {
                        path.moveTo(px, py)
                        fill.moveTo(px, h)
                        fill.lineTo(px, py)
                    } else {
                        path.lineTo(px, py)
                        fill.lineTo(px, py)
                    }
                }
                fill.lineTo(w, h)
                fill.close()

                drawPath(
                    path = fill,
                    brush = Brush.verticalGradient(
                        colors = listOf(lineColor.copy(alpha = 0.24f), lineColor.copy(alpha = 0.02f)),
                        startY = 0f,
                        endY = h,
                    ),
                )
                drawPath(path, color = lineColor, style = Stroke(width = 5.5f, cap = StrokeCap.Round))

                // Current point dot
                val lastY = h - ((acc.toFloat() / maxY) * h).coerceIn(0f, h)
                drawCircle(SurfaceWhite, radius = 8f, center = Offset(w, lastY))
                drawCircle(lineColor, radius = 5.5f, center = Offset(w, lastY))
            }

            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                MiniLegend("Actual (${fmtMoney(acc)})", if (acc > paceAtEnd) ChartPalette.coral else ChartPalette.indigo)
                MiniLegend("Target pace (${fmtMoney(paceAtEnd)})", ChartPalette.slate)
            }
        }
    }
}

/** Mon–Sun Spending Rhythm Chart ("When You Spend"). */
@Composable
fun DayOfWeekSpendingChart(
    series: List<DailySpendPoint>,
    modifier: Modifier = Modifier,
) {
    if (series.isEmpty()) return
    val totals = DoubleArray(7)
    val counts = IntArray(7)
    series.forEach { pt ->
        val dow = runCatching { LocalDate.parse(pt.date.take(10)).dayOfWeek }.getOrNull() ?: return@forEach
        val idx = dow.value - 1 // Mon=0 .. Sun=6
        totals[idx] += pt.total
        counts[idx]++
    }
    val avgs = DoubleArray(7) { i -> if (counts[i] > 0) totals[i] / counts[i] else 0.0 }
    val maxAvg = max(10.0, avgs.maxOrNull() ?: 10.0)
    val peakIdx = avgs.indices.maxByOrNull { avgs[it] } ?: 5
    val labels = listOf("M", "T", "W", "T", "F", "S", "S")
    val fullNames = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(112.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(SurfaceTint)
                .padding(horizontal = 12.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom,
        ) {
            avgs.forEachIndexed { idx, avg ->
                val frac = (avg / maxAvg).toFloat().coerceIn(0.06f, 1f)
                val isPeak = idx == peakIdx && avg > 0.0
                val isWeekend = idx >= 4
                val barColor = when {
                    isPeak -> ChartPalette.coral
                    isWeekend -> ChartPalette.indigo
                    else -> ChartPalette.slate
                }
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Bottom,
                ) {
                    Text(
                        if (avg >= 1.0) "$${avg.roundToInt()}" else "",
                        fontSize = 10.sp,
                        color = if (isPeak) ChartPalette.coral else InkSecondary,
                        fontWeight = if (isPeak) FontWeight.Bold else FontWeight.Normal,
                    )
                    Spacer(Modifier.height(4.dp))
                    Box(
                        modifier = Modifier
                            .width(18.dp)
                            .height((56f * frac).dp)
                            .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp, bottomStart = 3.dp, bottomEnd = 3.dp))
                            .background(barColor),
                    )
                    Spacer(Modifier.height(5.dp))
                    Text(
                        labels[idx],
                        fontSize = 11.sp,
                        fontWeight = if (isPeak) FontWeight.Bold else FontWeight.Medium,
                        color = if (isPeak) InkPrimary else InkSecondary,
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "Highest spend day: ${fullNames[peakIdx]} (avg ${fmtMoney(avgs[peakIdx])}/day)",
            style = MaterialTheme.typography.labelSmall,
            color = InkSecondary,
        )
    }
}

/** Ultra-clean compact sparkline for Home screen cash-flow pulse. */
@Composable
fun MiniSpendSparkline(
    series: List<DailySpendPoint>,
    modifier: Modifier = Modifier,
) {
    val pts = series.takeLast(14)
    if (pts.size < 2) return
    val maxY = max(20.0, pts.maxOf { it.total }).toFloat()
    Canvas(modifier = modifier.fillMaxWidth().height(48.dp)) {
        val w = size.width
        val h = size.height
        val n = max(1, pts.size - 1)
        val path = Path()
        val fill = Path()
        pts.forEachIndexed { idx, pt ->
            val x = (idx.toFloat() / n) * w
            val y = h - ((pt.total.toFloat() / maxY) * (h - 6f)) - 3f
            if (idx == 0) {
                path.moveTo(x, y)
                fill.moveTo(x, h)
                fill.lineTo(x, y)
            } else {
                path.lineTo(x, y)
                fill.lineTo(x, y)
            }
        }
        fill.lineTo(w, h)
        fill.close()
        drawPath(
            path = fill,
            brush = Brush.verticalGradient(
                listOf(BrandGreen.copy(alpha = 0.22f), BrandGreen.copy(alpha = 0.0f)),
                startY = 0f,
                endY = h,
            ),
        )
        drawPath(path, color = BrandGreen, style = Stroke(width = 4.5f, cap = StrokeCap.Round))
    }
}

@Composable
private fun MiniLegend(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(5.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = InkSecondary)
    }
}
