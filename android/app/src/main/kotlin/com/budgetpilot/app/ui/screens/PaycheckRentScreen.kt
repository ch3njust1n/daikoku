package com.budgetpilot.app.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.budgetpilot.app.data.RentAffordabilityResult
import com.budgetpilot.app.data.UserProfile
import com.budgetpilot.app.engine.FinanceEngine
import com.budgetpilot.app.ui.theme.BorderHairline
import com.budgetpilot.app.ui.theme.BrandGreen
import com.budgetpilot.app.ui.theme.InkPrimary
import com.budgetpilot.app.ui.theme.InkSecondary
import com.budgetpilot.app.ui.theme.SurfaceTint
import kotlin.math.max
import kotlin.math.round

@Composable
fun PaycheckRentScreen(
    snap: DashboardSnapshot,
    rentPreview: RentAffordabilityResult,
    onSaveProfile: (UserProfile) -> Unit,
    onPreviewRent: (Double, Double) -> Unit,
) {
    val p = snap.profile
    val pc = snap.paycheck

    var payType by remember(p) { mutableStateOf(p.payType) }
    var payFreq by remember(p) { mutableStateOf(p.payFrequency) }
    var grossText by remember(p) { mutableStateOf(p.grossAnnual.toInt().toString()) }
    var hourlyText by remember(p) { mutableStateOf(p.hourlyRate.toString()) }
    var hoursText by remember(p) { mutableStateOf(p.hoursPerWeek.toInt().toString()) }
    var stateCode by remember(p) { mutableStateOf(p.state) }
    var filingStatus by remember(p) { mutableStateOf(p.filingStatus) }
    var k401Text by remember(p) { mutableStateOf(p.retirement401kPct.toString()) }
    var healthText by remember(p) { mutableStateOf(p.healthPerPaycheck.toString()) }
    var hsaText by remember(p) { mutableStateOf(p.hsaPerPaycheck.toString()) }
    var essentialsText by remember(p) { mutableStateOf(p.nonRentEssentials.toInt().toString()) }
    var utilitiesText by remember(p) { mutableStateOf(p.utilitiesMonthly.toInt().toString()) }
    var rentSlider by remember(p.candidateRent) { mutableFloatStateOf(p.candidateRent.toFloat().coerceIn(500f, 5000f)) }

    LaunchedEffect(rentSlider, utilitiesText) {
        onPreviewRent(rentSlider.toDouble(), utilitiesText.toDoubleOrNull() ?: p.utilitiesMonthly)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item { Spacer(Modifier.height(4.dp)) }

        // Clean Paycheck Hero
        item {
            SectionCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Take-home pay", style = MaterialTheme.typography.titleSmall, color = InkSecondary)
                    StatusPill("${pc.takeHomePct}% net", positive = true)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    fmtMoney(pc.netPerPaycheck, 2),
                    fontSize = 34.sp,
                    fontWeight = FontWeight.Bold,
                    color = InkPrimary,
                    letterSpacing = (-0.8).sp,
                )
                Text(
                    "per check • ${fmtMoney(pc.monthlyNetBudgetBase)}/mo base",
                    style = MaterialTheme.typography.bodySmall,
                    color = InkSecondary,
                )
                Spacer(Modifier.height(14.dp))
                val totalTaxes = pc.federalPerCheck + pc.statePerCheck + pc.stateSdiPerCheck + pc.localPerCheck + pc.socialSecurityPerCheck + pc.medicarePerCheck
                val totalDed = pc.pretax401kPerCheck + pc.pretaxBenefitsPerCheck
                StackedBar(
                    listOf(
                        pc.netPerPaycheck.toFloat() to BrandGreen,
                        totalTaxes.toFloat() to Color(0xFF94A3B8),
                        totalDed.toFloat() to Color(0xFFCBD5E1),
                    )
                )
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Taxes ${fmtMoney(totalTaxes)}/check", style = MaterialTheme.typography.labelSmall, color = InkSecondary)
                    if (pc.extraPaychecksAnnual > 0) {
                        Text("+${fmtMoney(pc.extraPaychecksAnnual)}/yr bonus checks", style = MaterialTheme.typography.labelSmall, color = BrandGreen)
                    }
                }
            }
        }

        // Monthly Cash-Flow Allocation Donut
        item {
            val housing = rentPreview.allInHousing
            val essentials = p.nonRentEssentials
            val debtFlow = snap.debtComparison.totalMinimums + p.extraDebtPayment
            val goalsFlow = snap.analytics.monthlyGoalConstraint
            val freeCash = max(0.0, pc.monthlyNetBudgetBase - housing - essentials - debtFlow - goalsFlow)
            val flowSlices = listOf(
                DonutSlice("Housing", housing, ChartPalette.slices[0]),
                DonutSlice("Essentials", essentials, ChartPalette.slices[2]),
                DonutSlice("Debt payoff", debtFlow, ChartPalette.slices[5]),
                DonutSlice("Goals", goalsFlow, ChartPalette.slices[3]),
                DonutSlice("Free cash", freeCash, ChartPalette.slices[1]),
            )
            SectionCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Monthly cash flow", style = MaterialTheme.typography.titleMedium, color = InkPrimary)
                    StatusPill("${fmtMoney(pc.monthlyNetBudgetBase)}/mo")
                }
                Spacer(Modifier.height(14.dp))
                SpendingDonutChart(
                    slices = flowSlices,
                    centerLabel = "net/mo",
                    centerValue = fmtMoney(pc.monthlyNetBudgetBase),
                )
            }
        }

        // Clean Rent Simulator
        item {
            val isBad = rentPreview.verdict == "danger" || rentPreview.verdict == "tight"
            SectionCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Rent target", style = MaterialTheme.typography.titleMedium)
                    StatusPill(
                        text = when (rentPreview.verdict) {
                            "crusher" -> "Optimal"
                            "healthy" -> "Safe"
                            "caution" -> "Tight"
                            else -> "Too high"
                        },
                        positive = !isBad && rentPreview.verdict != "caution",
                        alert = isBad,
                    )
                }
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(SurfaceTint).padding(12.dp)) {
                        Column {
                            Text("Best", style = MaterialTheme.typography.labelSmall, color = BrandGreen)
                            Spacer(Modifier.height(2.dp))
                            Text(fmtMoney(rentPreview.debtCrusherRent), fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        }
                    }
                    Box(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(SurfaceTint).padding(12.dp)) {
                        Column {
                            Text("Safe", style = MaterialTheme.typography.labelSmall, color = InkSecondary)
                            Spacer(Modifier.height(2.dp))
                            Text(fmtMoney(rentPreview.balancedRent), fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        }
                    }
                    Box(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(SurfaceTint).padding(12.dp)) {
                        Column {
                            Text("Max", style = MaterialTheme.typography.labelSmall, color = InkSecondary)
                            Spacer(Modifier.height(2.dp))
                            Text(fmtMoney(rentPreview.hardCeilingRent), fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(fmtMoney(rentSlider.toDouble()) + "/mo", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text("Debt-free ${rentPreview.debtFreeDate}", style = MaterialTheme.typography.bodySmall, color = BrandGreen, fontWeight = FontWeight.SemiBold)
                }
                val maxRange = max(4500f, (rentPreview.hardCeilingRent + 1000).toFloat())
                Slider(
                    value = rentSlider.coerceIn(500f, maxRange),
                    onValueChange = { rentSlider = round(it / 25f) * 25f },
                    valueRange = 500f..maxRange,
                )
                Button(
                    onClick = {
                        onSaveProfile(
                            p.copy(
                                candidateRent = rentSlider.toDouble(),
                                utilitiesMonthly = utilitiesText.toDoubleOrNull() ?: p.utilitiesMonthly,
                            )
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Save ${fmtMoney(rentSlider.toDouble())}/mo")
                }
            }
        }

        // Expandable Tax Breakdown
        item {
            ExpandableSectionCard(
                title = "Tax breakdown",
                subtitle = "${pc.effectiveTaxRatePct}% effective rate",
                initiallyExpanded = false,
            ) {
                val rows = listOf(
                    "Gross" to pc.grossPerPaycheck,
                    "Federal" to -pc.federalPerCheck,
                    "${p.state} + SDI" to -(pc.statePerCheck + pc.stateSdiPerCheck),
                    "Social Security" to -pc.socialSecurityPerCheck,
                    "Medicare" to -pc.medicarePerCheck,
                    "401(k) + Benefits" to -(pc.pretax401kPerCheck + pc.pretaxBenefitsPerCheck),
                    "Net" to pc.netPerPaycheck,
                )
                rows.forEachIndexed { idx, (lbl, v) ->
                    val isNet = idx == rows.lastIndex
                    if (isNet) HorizontalDivider(color = BorderHairline, modifier = Modifier.padding(vertical = 6.dp))
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(lbl, style = MaterialTheme.typography.bodyMedium, fontWeight = if (isNet) FontWeight.Bold else FontWeight.Normal)
                        Text(fmtMoney(v, 2), style = MaterialTheme.typography.bodyMedium, fontWeight = if (isNet) FontWeight.Bold else FontWeight.Medium, color = if (isNet) BrandGreen else InkPrimary)
                    }
                }
            }
        }

        // Expandable Edit Paycheck Form
        item {
            ExpandableSectionCard(
                title = "Edit income & deductions",
                subtitle = "${fmtMoney(p.grossAnnual)}/yr • ${p.state}",
                initiallyExpanded = false,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SimpleDropdown(
                        label = "Pay type",
                        selectedLabel = if (payType == "hourly") "Hourly" else "Salary",
                        options = listOf("salary" to "Salary", "hourly" to "Hourly"),
                        onSelected = { payType = it },
                        modifier = Modifier.weight(1f),
                    )
                    SimpleDropdown(
                        label = "Frequency",
                        selectedLabel = payFreq,
                        options = listOf("biweekly" to "Biweekly", "semimonthly" to "Semi-monthly", "weekly" to "Weekly", "monthly" to "Monthly"),
                        onSelected = { payFreq = it },
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(10.dp))
                if (payType == "hourly") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(value = hourlyText, onValueChange = { hourlyText = it }, label = { Text("Hourly ($)") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f))
                        OutlinedTextField(value = hoursText, onValueChange = { hoursText = it }, label = { Text("Hrs/wk") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f))
                    }
                } else {
                    OutlinedTextField(value = grossText, onValueChange = { grossText = it }, label = { Text("Annual salary ($)") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SimpleDropdown(label = "State", selectedLabel = stateCode, options = FinanceEngine.allStates.map { it to it }, onSelected = { stateCode = it }, modifier = Modifier.weight(0.8f))
                    SimpleDropdown(
                        label = "Filing",
                        selectedLabel = filingStatus.replace("_", " "),
                        options = listOf("single" to "Single", "married_joint" to "Married joint", "head_of_household" to "Head of house"),
                        onSelected = { filingStatus = it },
                        modifier = Modifier.weight(1.2f),
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = k401Text, onValueChange = { k401Text = it }, label = { Text("401k %") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f))
                    OutlinedTextField(value = healthText, onValueChange = { healthText = it }, label = { Text("Health $") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f))
                    OutlinedTextField(value = hsaText, onValueChange = { hsaText = it }, label = { Text("HSA $") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = essentialsText, onValueChange = { essentialsText = it }, label = { Text("Essentials/mo") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f))
                    OutlinedTextField(value = utilitiesText, onValueChange = { utilitiesText = it }, label = { Text("Utilities/mo") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(14.dp))
                Button(
                    onClick = {
                        onSaveProfile(
                            p.copy(
                                payType = payType,
                                payFrequency = payFreq,
                                grossAnnual = grossText.toDoubleOrNull() ?: p.grossAnnual,
                                hourlyRate = hourlyText.toDoubleOrNull() ?: p.hourlyRate,
                                hoursPerWeek = hoursText.toDoubleOrNull() ?: p.hoursPerWeek,
                                state = stateCode,
                                filingStatus = filingStatus,
                                retirement401kPct = k401Text.toDoubleOrNull() ?: 0.0,
                                healthPerPaycheck = healthText.toDoubleOrNull() ?: 0.0,
                                hsaPerPaycheck = hsaText.toDoubleOrNull() ?: 0.0,
                                nonRentEssentials = essentialsText.toDoubleOrNull() ?: p.nonRentEssentials,
                                utilitiesMonthly = utilitiesText.toDoubleOrNull() ?: p.utilitiesMonthly,
                                candidateRent = rentSlider.toDouble(),
                            )
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Save")
                }
            }
        }

        item { Spacer(Modifier.height(24.dp)) }
    }
}
