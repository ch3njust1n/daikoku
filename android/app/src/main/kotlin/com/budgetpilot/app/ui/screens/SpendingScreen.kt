package com.budgetpilot.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.budgetpilot.app.data.DashboardSnapshot
import com.budgetpilot.app.data.WeeklyReportSummary
import com.budgetpilot.app.ui.theme.AlertRed
import com.budgetpilot.app.ui.theme.BorderHairline
import com.budgetpilot.app.ui.theme.BrandAccent
import com.budgetpilot.app.ui.theme.BrandGreen
import com.budgetpilot.app.ui.theme.InkPrimary
import com.budgetpilot.app.ui.theme.InkSecondary
import com.budgetpilot.app.ui.theme.SurfaceTint
import com.budgetpilot.app.ui.theme.SurfaceWhite
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.Surface
import androidx.compose.ui.unit.sp
import java.time.LocalDate

@Composable
fun SpendingScreen(
    snap: DashboardSnapshot,
    weeklyReport: WeeklyReportSummary? = null,
    weeklyReportLoading: Boolean = false,
    onRefreshWeeklyReport: () -> Unit = {},
    onSaveBudgetCap: (String, Double, String) -> Unit,
    onUpdateTx: (Long, String, String) -> Unit,
    onDeleteTx: (Long) -> Unit,
) {
    val an = snap.analytics
    var timeframe by remember { mutableIntStateOf(0) } // 0=Month, 1=Quarter
    var includeBills by remember { mutableStateOf(true) }
    var editingCat by remember { mutableStateOf<String?>(null) }
    var txSearch by remember { mutableStateOf("") }
    var editingTxId by remember { mutableStateOf<Long?>(null) }

    val cutoffDate = remember(timeframe) {
        val today = LocalDate.now()
        (if (timeframe == 0) today.withDayOfMonth(1) else today.minusDays(90)).toString()
    }
    val billCats = setOf("Housing & Rent", "Utilities", "Insurance", "Subscriptions")
    val periodTx = remember(snap.transactions, cutoffDate, includeBills) {
        snap.transactions.filter { tx ->
            tx.txType.equals("expense", ignoreCase = true) &&
                tx.date >= cutoffDate &&
                (includeBills || tx.category !in billCats)
        }
    }
    val allCategories = remember(snap.budgets) {
        (snap.budgets.map { it.category } + listOf("Dining Out", "Groceries", "Shopping", "Subscriptions", "Utilities", "Other")).distinct().sorted()
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item { Spacer(Modifier.height(4.dp)) }

        // 0. Weekly Spending & Habit Deviation Report
        item {
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Weekly Habit Report", style = MaterialTheme.typography.titleMedium, color = InkPrimary)
                        Text(
                            text = if (weeklyReport != null) "${weeklyReport.weekStart} to ${weeklyReport.weekEnd}" else "7-day deviation & forecast impact",
                            style = MaterialTheme.typography.labelSmall,
                            color = InkSecondary,
                        )
                    }
                    OutlinedButton(
                        onClick = onRefreshWeeklyReport,
                        enabled = !weeklyReportLoading,
                    ) {
                        Text(if (weeklyReportLoading) "…" else "Refresh", fontSize = 12.sp)
                    }
                }

                if (weeklyReport == null) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "Tap Refresh to analyze the last 7 days for abnormal habits and debt-forecast drift.",
                        style = MaterialTheme.typography.bodySmall,
                        color = InkSecondary,
                    )
                } else {
                    val statusColor = when (weeklyReport.status) {
                        "off_track" -> AlertRed
                        "watch" -> Color(0xFFFBBF24)
                        else -> BrandGreen
                    }
                    val statusLabel = when (weeklyReport.status) {
                        "off_track" -> "Off Forecast Pace"
                        "watch" -> "Habit Watch"
                        else -> "On Track"
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(SurfaceTint)
                                .padding(10.dp),
                        ) {
                            Text("7d Spent", style = MaterialTheme.typography.labelSmall, color = InkSecondary)
                            Text(fmtMoney(weeklyReport.totalSpent), fontWeight = FontWeight.Bold, fontSize = 15.sp, color = InkPrimary)
                            Text("avg ${fmtMoney(weeklyReport.baselineWeeklyAvg)}", fontSize = 10.5.sp, color = InkSecondary)
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(SurfaceTint)
                                .padding(10.dp),
                        ) {
                            Text("Monthly Drift", style = MaterialTheme.typography.labelSmall, color = InkSecondary)
                            Text(
                                if (weeklyReport.monthlyDriftDollars > 0) "+${fmtMoney(weeklyReport.monthlyDriftDollars)}" else "$0",
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                                color = if (weeklyReport.monthlyDriftDollars > 50) AlertRed else BrandGreen,
                            )
                            Text(statusLabel, fontSize = 10.5.sp, color = statusColor, fontWeight = FontWeight.SemiBold)
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(SurfaceTint)
                                .padding(10.dp),
                        ) {
                            Text("Forecast", style = MaterialTheme.typography.labelSmall, color = InkSecondary)
                            Text(
                                if (weeklyReport.debtFreeDelayMonths > 0) "+${weeklyReport.debtFreeDelayMonths} mo" else "On Time",
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                                color = if (weeklyReport.debtFreeDelayMonths > 0) Color(0xFFFBBF24) else BrandGreen,
                            )
                            Text(
                                if (weeklyReport.extraInterestCost > 0) "+${fmtMoney(weeklyReport.extraInterestCost)} int" else "0 extra int",
                                fontSize = 10.5.sp,
                                color = InkSecondary,
                            )
                        }
                    }

                    if (weeklyReport.anomalies.isNotEmpty()) {
                        Spacer(Modifier.height(12.dp))
                        Text("Habit & Deviation Alerts", style = MaterialTheme.typography.labelMedium, color = InkSecondary, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(6.dp))
                        weeklyReport.anomalies.take(4).forEach { a ->
                            val accent = when (a.severity) {
                                "high" -> AlertRed
                                "medium" -> Color(0xFFFBBF24)
                                else -> BrandAccent
                            }
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = SurfaceTint,
                                border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
                                modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(a.title, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = InkPrimary, modifier = Modifier.weight(1f))
                                        if (a.monthlyImpact >= 20.0) {
                                            Text("+${fmtMoney(a.monthlyImpact)}/mo", style = MaterialTheme.typography.labelSmall, color = accent, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                    Spacer(Modifier.height(2.dp))
                                    Text(a.detail, style = MaterialTheme.typography.labelSmall, color = InkSecondary)
                                }
                            }
                        }
                    }

                    if (weeklyReport.summaryText.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = weeklyReport.summaryText.replace("**", ""),
                            style = MaterialTheme.typography.bodySmall,
                            color = InkPrimary.copy(alpha = 0.9f),
                            lineHeight = 18.sp,
                        )
                    }
                }
            }
        }

        // 1. Clean Spending Breakdown (Month | Quarter + Category Donut)
        item {
            val donutSlices = periodTx
                .groupBy { it.category.ifBlank { "Other" } }
                .mapValues { (_, list) -> list.sumOf { it.amount } }
                .entries
                .sortedByDescending { it.value }
                .mapIndexed { idx, (cat, sum) ->
                    DonutSlice(cat, sum, ChartPalette.slices[idx % ChartPalette.slices.size])
                }
            val donutTotal = donutSlices.sumOf { it.value }

            SectionCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(SurfaceTint)
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf("This Month", "Last 90 Days").forEachIndexed { idx, lbl ->
                        val sel = timeframe == idx
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (sel) SurfaceWhite else Color.Transparent)
                                .clickable { timeframe = idx }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(lbl, style = MaterialTheme.typography.labelSmall, fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal, color = if (sel) InkPrimary else InkSecondary)
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Where you spend", style = MaterialTheme.typography.titleMedium, color = InkPrimary)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Bills", style = MaterialTheme.typography.labelSmall, color = InkSecondary)
                        Switch(checked = includeBills, onCheckedChange = { includeBills = it })
                    }
                }
                Spacer(Modifier.height(10.dp))
                SpendingDonutChart(
                    slices = donutSlices,
                    centerLabel = if (timeframe == 0) "month" else "90d",
                    centerValue = fmtMoney(donutTotal),
                )
            }
        }

        // 2. Budgets (Collapsible, Tap Any Category to Edit Limit)
        item {
            ExpandableSectionCard(
                title = "Monthly budgets",
                subtitle = "${fmtMoney(an.categoryForecasts.sumOf { it.actualMtd })} of ${fmtMoney(an.totalMonthlyBudget)}",
                initiallyExpanded = false,
            ) {
                an.categoryForecasts.filter { it.budgetLimit > 0 || it.actualMtd > 0 }.forEachIndexed { idx, cf ->
                    if (idx > 0) HorizontalDivider(color = BorderHairline, modifier = Modifier.padding(vertical = 10.dp))
                    val isEditing = editingCat == cf.category
                    var capInput by remember(cf.category, cf.budgetLimit) { mutableStateOf(cf.budgetLimit.toInt().toString()) }
                    val over = cf.status == "over_pace"
                    val frac = if (cf.budgetLimit > 0) (cf.actualMtd / cf.budgetLimit).toFloat().coerceIn(0f, 1f) else 0f

                    Column(Modifier.fillMaxWidth().clickable { editingCat = if (isEditing) null else cf.category }) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(cf.category, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text("${fmtMoney(cf.actualMtd)} / ${fmtMoney(cf.budgetLimit)}", style = MaterialTheme.typography.bodySmall, color = if (over) AlertRed else InkSecondary)
                        }
                        Spacer(Modifier.height(6.dp))
                        LinearProgressIndicator(
                            progress = { frac },
                            modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(99.dp)),
                            color = if (over) AlertRed else BrandGreen,
                            trackColor = SurfaceTint,
                        )
                        AnimatedVisibility(visible = isEditing) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.padding(top = 10.dp),
                            ) {
                                OutlinedTextField(
                                    value = capInput,
                                    onValueChange = { capInput = it },
                                    label = { Text("Limit ($)") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier.weight(1f),
                                )
                                OutlinedButton(
                                    onClick = {
                                        capInput.toDoubleOrNull()?.let {
                                            onSaveBudgetCap(cf.category, it, cf.kind)
                                            editingCat = null
                                        }
                                    },
                                    modifier = Modifier.width(84.dp),
                                ) { Text("Save") }
                            }
                        }
                    }
                }
            }
        }

        // 3. Clean Searchable Transactions (Tap to Rename / Recategorize / Delete)
        item {
            val q = txSearch.trim().lowercase()
            val shownTx = remember(snap.transactions, q) {
                if (q.isBlank()) snap.transactions.take(40)
                else snap.transactions.filter {
                    it.merchant.lowercase().contains(q) || it.category.lowercase().contains(q)
                }.take(60)
            }
            SectionCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Transactions", style = MaterialTheme.typography.titleMedium)
                    Text("Tap to edit", style = MaterialTheme.typography.labelSmall, color = InkSecondary)
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = txSearch,
                    onValueChange = { txSearch = it },
                    placeholder = { Text("Search transactions…") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                if (shownTx.isEmpty()) {
                    Text("No matching transactions.", style = MaterialTheme.typography.bodyMedium, color = InkSecondary)
                } else {
                    shownTx.forEachIndexed { idx, tx ->
                        if (idx > 0) HorizontalDivider(color = BorderHairline, modifier = Modifier.padding(vertical = 8.dp))
                        val isEditing = editingTxId == tx.id
                        var editMerch by remember(tx.id, tx.merchant) { mutableStateOf(tx.merchant) }
                        var editCat by remember(tx.id, tx.category) { mutableStateOf(tx.category) }

                        Column(Modifier.fillMaxWidth().clickable { editingTxId = if (isEditing) null else tx.id }) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(tx.merchant, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                    Text("${tx.date} • ${tx.category}", style = MaterialTheme.typography.bodySmall, color = InkSecondary)
                                }
                                Text(fmtMoney(tx.amount, 2), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            }
                            AnimatedVisibility(visible = isEditing) {
                                Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = editMerch,
                                        onValueChange = { editMerch = it },
                                        label = { Text("Rename") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    SimpleDropdown(
                                        label = "Category",
                                        selectedLabel = editCat,
                                        options = allCategories.map { it to it },
                                        onSelected = { editCat = it },
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(
                                            onClick = { onUpdateTx(tx.id, editMerch, editCat); editingTxId = null },
                                            modifier = Modifier.weight(1f),
                                        ) { Text("Save") }
                                        OutlinedButton(onClick = { onDeleteTx(tx.id); editingTxId = null }) {
                                            Text("Delete", color = AlertRed)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(84.dp)) }
    }
}
