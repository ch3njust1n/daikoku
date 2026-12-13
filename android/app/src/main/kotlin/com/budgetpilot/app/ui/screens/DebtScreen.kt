package com.budgetpilot.app.ui.screens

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.unit.sp
import com.budgetpilot.app.data.DashboardSnapshot
import com.budgetpilot.app.engine.FinanceEngine
import com.budgetpilot.app.ui.theme.AlertRed
import com.budgetpilot.app.ui.theme.BorderHairline
import com.budgetpilot.app.ui.theme.BrandGreen
import com.budgetpilot.app.ui.theme.InkPrimary
import com.budgetpilot.app.ui.theme.InkSecondary
import com.budgetpilot.app.ui.theme.SurfaceTint
import com.budgetpilot.app.ui.theme.SurfaceWhite
import kotlin.math.max
import kotlin.math.round

@Composable
fun DebtScreen(
    snap: DashboardSnapshot,
    onExtraPaymentChanged: (Double) -> Unit,
    onSavePayoffPlan: (extraMonthly: Double, rent: Double, utilities: Double, strategy: String) -> Unit,
    onAddDebt: (String, String, Double, Double, Double) -> Unit,
    onDeleteDebt: (Long) -> Unit,
) {
    var mode by remember { mutableStateOf("forecast") } // debt | forecast
    var extraSlider by remember(snap.debtComparison.extraMonthly) {
        mutableFloatStateOf(snap.debtComparison.extraMonthly.toFloat().coerceIn(0f, 5000f))
    }
    var strategy by remember(snap.profile.debtStrategy) {
        mutableStateOf(if (snap.profile.debtStrategy == "snowball") "snowball" else "avalanche")
    }
    val liveDc = remember(snap.debts, extraSlider, snap.profile.annualInflationPct) {
        FinanceEngine.compareDebtStrategies(snap.debts, extraSlider.toDouble(), snap.profile.annualInflationPct)
    }
    val activeSim = if (strategy == "snowball") liveDc.snowball else liveDc.avalanche

    var name by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("Credit Card") }
    var balanceText by remember { mutableStateOf("") }
    var aprText by remember { mutableStateOf("") }
    var minText by remember { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item { Spacer(Modifier.height(4.dp)) }

        // Top Switcher: Forecast & Plan | Accounts & Debt
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(SurfaceTint)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                listOf("forecast" to "Forecast & Plan", "debt" to "Accounts & Mix").forEach { (id, label) ->
                    val sel = mode == id
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(9.dp))
                            .background(if (sel) SurfaceWhite else Color.Transparent)
                            .clickable { mode = id }
                            .padding(vertical = 9.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (sel) InkPrimary else InkSecondary,
                        )
                    }
                }
            }
        }

        if (mode == "forecast") {
            item {
                ForecastSectionContent(
                    snap = snap,
                    savedPayoffPlan = null,
                    onSavePlan = { plan ->
                        onSavePayoffPlan(plan.extraMonthly, plan.estRent, plan.estUtilities, plan.strategy)
                    },
                )
            }
            item { Spacer(Modifier.height(84.dp)) }
            return@LazyColumn
        }

        // Hero Debt-Free Card + Live Payoff Plan Controls
        item {
            SectionCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Debt-free target", style = MaterialTheme.typography.titleSmall, color = InkSecondary)
                    if (liveDc.interestSavedVsMinimums > 0) {
                        StatusPill("Saves ${fmtMoney(liveDc.interestSavedVsMinimums)}", positive = true)
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    if (liveDc.totalDebt > 0) activeSim.payoffDate else "Debt-free",
                    fontSize = 34.sp,
                    fontWeight = FontWeight.Bold,
                    color = BrandGreen,
                    letterSpacing = (-0.8).sp,
                )
                Text(
                    "${fmtMoney(liveDc.totalDebt)} total • ${activeSim.months} months (${liveDc.weightedAprPct}% avg APR)",
                    style = MaterialTheme.typography.bodySmall,
                    color = InkSecondary,
                )

                Spacer(Modifier.height(14.dp))
                // Avalanche | Snowball Strategy Toggle
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(SurfaceTint)
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf("avalanche" to "Avalanche (APR)", "snowball" to "Snowball (Smallest)").forEach { (id, label) ->
                        val selected = strategy == id
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (selected) SurfaceWhite else Color.Transparent)
                                .clickable { strategy = id }
                                .padding(vertical = 8.dp),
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

                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Extra payment", style = MaterialTheme.typography.bodyMedium, color = InkSecondary)
                    Text("+${fmtMoney(extraSlider.toDouble())}/mo", style = MaterialTheme.typography.titleMedium, color = BrandGreen)
                }
                Slider(
                    value = extraSlider,
                    onValueChange = { extraSlider = round(it / 50f) * 50f },
                    valueRange = 0f..5000f,
                )
                Button(
                    onClick = { onExtraPaymentChanged(extraSlider.toDouble()) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Save Payoff Plan (+${fmtMoney(extraSlider.toDouble())}/mo)", maxLines = 1)
                }
                Spacer(Modifier.height(12.dp))
                DebtPayoffCanvasChart(
                    minimums = liveDc.minimumsOnly.timeline,
                    avalanche = liveDc.avalanche.timeline,
                    snowball = liveDc.snowball.timeline,
                )
            }
        }

        // Live Per-Account Payoff Schedule
        if (activeSim.payoffOrder.isNotEmpty()) {
            item {
                val maxMo = max(1, activeSim.payoffOrder.maxOf { it.paidOffMonth })
                SectionCard {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Payoff schedule", style = MaterialTheme.typography.titleMedium, color = InkPrimary)
                        StatusPill(if (strategy == "snowball") "Snowball" else "Avalanche", positive = true)
                    }
                    Spacer(Modifier.height(12.dp))
                    activeSim.payoffOrder.forEachIndexed { idx, m ->
                        if (idx > 0) HorizontalDivider(color = BorderHairline, modifier = Modifier.padding(vertical = 10.dp))
                        val frac = (m.paidOffMonth.toFloat() / maxMo).coerceIn(0.06f, 1f)
                        Column(Modifier.fillMaxWidth()) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text(m.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = InkPrimary, modifier = Modifier.weight(1f))
                                Text(m.paidOffDate, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = Color(0xFF34D399))
                            }
                            Spacer(Modifier.height(2.dp))
                            Text(
                                "${m.paidOffMonth} mo • ${fmtMoney(m.initialBalance)} @ ${m.apr}% • ${fmtMoney(m.interestPaid)} interest",
                                style = MaterialTheme.typography.bodySmall,
                                color = InkSecondary,
                            )
                            Spacer(Modifier.height(6.dp))
                            LinearProgressIndicator(
                                progress = { frac },
                                modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(99.dp)),
                                color = if (m.apr >= 20.0) AlertRed else BrandGreen,
                                trackColor = SurfaceTint,
                            )
                        }
                    }
                }
            }
        }

        // Debt Composition Donut (when multiple accounts exist)
        if (snap.debts.size >= 2) {
            item {
                val debtSlices = snap.debts
                    .filter { it.balance > 0.01 }
                    .sortedByDescending { it.balance }
                    .mapIndexed { idx, d ->
                        DonutSlice(d.name, d.balance, ChartPalette.slices[idx % ChartPalette.slices.size])
                    }
                SectionCard {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Debt mix", style = MaterialTheme.typography.titleMedium, color = InkPrimary)
                        StatusPill("${snap.debts.size} accounts")
                    }
                    Spacer(Modifier.height(14.dp))
                    SpendingDonutChart(
                        slices = debtSlices,
                        centerLabel = "total",
                        centerValue = fmtMoney(liveDc.totalDebt),
                    )
                }
            }
        }

        // Debt Accounts List
        item {
            SectionCard {
                Text("Accounts", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(10.dp))
                if (snap.debts.isEmpty()) {
                    Text("No debts added.", style = MaterialTheme.typography.bodyMedium, color = InkSecondary)
                } else {
                    snap.debts.forEachIndexed { idx, d ->
                        if (idx > 0) HorizontalDivider(color = BorderHairline, modifier = Modifier.padding(vertical = 8.dp))
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(d.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = InkPrimary)
                                Text(
                                    "${d.apr}% APR • min ${fmtMoney(d.minPayment)}/mo",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (d.apr >= 20.0) AlertRed else InkSecondary,
                                )
                            }
                            Text(fmtMoney(d.balance), style = MaterialTheme.typography.titleMedium, color = InkPrimary)
                            IconButton(onClick = { onDeleteDebt(d.id) }) {
                                Icon(Icons.Default.Delete, contentDescription = "Delete", tint = InkSecondary)
                            }
                        }
                    }
                }
            }
        }

        // Add Debt (collapsed unless 0 debts)
        item {
            ExpandableSectionCard(
                title = "+ Add debt",
                initiallyExpanded = snap.debts.isEmpty(),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name (e.g., Chase 4242)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SimpleDropdown(
                        label = "Type",
                        selectedLabel = category,
                        options = listOf("Credit Card", "Personal Loan", "Student Loan", "Auto Loan", "Other").map { it to it },
                        onSelected = { category = it },
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = balanceText,
                        onValueChange = { balanceText = it },
                        label = { Text("Balance ($)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = aprText,
                        onValueChange = { aprText = it },
                        label = { Text("APR %") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = minText,
                        onValueChange = { minText = it },
                        label = { Text("Min/mo ($)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = {
                        val bal = balanceText.toDoubleOrNull() ?: 0.0
                        val apr = aprText.toDoubleOrNull() ?: 0.0
                        val minP = minText.toDoubleOrNull() ?: 0.0
                        if (name.isNotBlank() && bal > 0.0) {
                            onAddDebt(name, category, bal, apr, minP)
                            name = ""; balanceText = ""; aprText = ""; minText = ""
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Add account")
                }
            }
        }

        item { Spacer(Modifier.height(24.dp)) }
    }
}
