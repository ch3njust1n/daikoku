package com.budgetpilot.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.budgetpilot.app.data.DailySpendPoint
import com.budgetpilot.app.data.TimelinePoint
import com.budgetpilot.app.ui.theme.AlertRed
import com.budgetpilot.app.ui.theme.AlertRedSoft
import com.budgetpilot.app.ui.theme.BorderHairline
import com.budgetpilot.app.ui.theme.BrandGreen
import com.budgetpilot.app.ui.theme.BrandGreenSoft
import com.budgetpilot.app.ui.theme.InkPrimary
import com.budgetpilot.app.ui.theme.InkSecondary
import com.budgetpilot.app.ui.theme.MutedSlate
import com.budgetpilot.app.ui.theme.SurfaceTint
import com.budgetpilot.app.ui.theme.SurfaceWhite
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

fun fmtMoney(amount: Double, decimals: Int = 0): String {
    val nf = NumberFormat.getNumberInstance(Locale.US).apply {
        minimumFractionDigits = decimals
        maximumFractionDigits = decimals
    }
    val prefix = if (amount < 0) "-$" else "$"
    return prefix + nf.format(abs(amount))
}

@Composable
fun SectionCard(
    modifier: Modifier = Modifier,
    borderColor: Color = BorderHairline,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceWhite),
        border = BorderStroke(1.dp, borderColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(modifier = Modifier.padding(20.dp), content = content)
    }
}

@Composable
fun ExpandableSectionCard(
    title: String,
    subtitle: String? = null,
    badgeText: String? = null,
    isWarning: Boolean = false,
    initiallyExpanded: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceWhite),
        border = BorderStroke(1.dp, BorderHairline),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, color = InkPrimary)
                    if (!subtitle.isNullOrBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = InkSecondary)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!badgeText.isNullOrBlank()) {
                        StatusPill(badgeText, positive = !isWarning, alert = isWarning)
                    }
                    Text(if (expanded) "▴" else "▾", color = InkSecondary, fontSize = 16.sp)
                }
            }
            AnimatedVisibility(visible = expanded) {
                Column {
                    Spacer(Modifier.height(16.dp))
                    content()
                }
            }
        }
    }
}

@Composable
fun StatusPill(
    text: String,
    positive: Boolean = false,
    alert: Boolean = false,
) {
    val (bg, fg) = when {
        alert -> AlertRedSoft to AlertRed
        positive -> BrandGreenSoft to BrandGreen
        else -> SurfaceTint to InkSecondary
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(text, style = MaterialTheme.typography.labelSmall, color = fg, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun SimpleDropdown(
    label: String,
    selectedLabel: String,
    options: List<Pair<String, String>>,
    onSelected: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    Column(modifier = modifier) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = InkSecondary)
        Spacer(Modifier.height(4.dp))
        Box {
            OutlinedButton(
                onClick = { expanded = true },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, BorderHairline),
            ) {
                Text(selectedLabel, maxLines = 1, color = InkPrimary, modifier = Modifier.weight(1f))
                Text("▾", color = InkSecondary)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                options.forEach { (id, display) ->
                    DropdownMenuItem(
                        text = { Text(display) },
                        onClick = {
                            expanded = false
                            onSelected(id)
                        },
                    )
                }
            }
        }
    }
}

@Composable
fun StackedBar(segments: List<Pair<Float, Color>>, modifier: Modifier = Modifier) {
    val total = segments.sumOf { max(0f, it.first).toDouble() }.toFloat().coerceAtLeast(1f)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(10.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(SurfaceTint),
    ) {
        segments.forEach { (w, color) ->
            val frac = max(0f, w) / total
            if (frac > 0.005f) {
                Box(modifier = Modifier.weight(frac).height(10.dp).background(color))
            }
        }
    }
}

@Composable
fun DebtPayoffCanvasChart(
    minimums: List<TimelinePoint>,
    avalanche: List<TimelinePoint>,
    snowball: List<TimelinePoint>,
    modifier: Modifier = Modifier,
) {
    val all = minimums + avalanche + snowball
    if (all.size < 2) return
    val maxX = max(1, all.maxOf { it.month }).toFloat()
    val maxY = max(100.0, all.maxOf { it.balance }).toFloat()

    Column(modifier = modifier) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(160.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(SurfaceTint)
                .padding(14.dp),
        ) {
            val w = size.width
            val h = size.height
            listOf(0f, 0.5f, 1f).forEach { frac ->
                val y = h * (1f - frac)
                drawLine(BorderHairline, Offset(0f, y), Offset(w, y), strokeWidth = 2f)
            }

            fun drawSeries(points: List<TimelinePoint>, color: Color, strokeWidth: Float) {
                if (points.size < 2) return
                val path = Path()
                points.forEachIndexed { idx, p ->
                    val x = (p.month / maxX) * w
                    val y = h - (p.balance.toFloat() / maxY) * h
                    if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, color = color, style = Stroke(width = strokeWidth, cap = StrokeCap.Round))
            }

            drawSeries(minimums, Color(0xFFCBD5E1), 5f)
            drawSeries(snowball, MutedSlate, 5f)
            drawSeries(avalanche, BrandGreen, 7f)
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            LegendDot("Avalanche", BrandGreen)
            LegendDot("Snowball", MutedSlate)
            LegendDot("Minimums", Color(0xFF94A3B8))
        }
    }
}

@Composable
fun DailySpendCanvasChart(series: List<DailySpendPoint>, modifier: Modifier = Modifier) {
    if (series.isEmpty()) return
    val maxY = max(25.0, series.maxOf { it.discretionary }).toFloat()
    Column(modifier = modifier) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(135.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(SurfaceTint)
                .padding(horizontal = 10.dp, vertical = 12.dp),
        ) {
            val w = size.width
            val h = size.height
            val slot = w / series.size
            val barW = (slot * 0.68f).coerceAtLeast(3f)
            series.forEachIndexed { idx, pt ->
                val barH = ((pt.discretionary.toFloat() / maxY) * h).coerceAtLeast(2f)
                val x = idx * slot + (slot - barW) / 2f
                val y = h - barH
                drawRoundRect(
                    color = if (pt.isWeekend) BrandGreen else Color(0xFF94A3B8),
                    topLeft = Offset(x, y),
                    size = Size(barW, barH),
                    cornerRadius = CornerRadius(5f, 5f),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            LegendDot("Weekday", Color(0xFF94A3B8))
            LegendDot("Weekend", BrandGreen)
            Spacer(Modifier.weight(1f))
            Text("Peak ${fmtMoney(maxY.toDouble())}", style = MaterialTheme.typography.labelSmall, color = InkSecondary)
        }
    }
}

@Composable
private fun LegendDot(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(5.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = InkSecondary)
    }
}
