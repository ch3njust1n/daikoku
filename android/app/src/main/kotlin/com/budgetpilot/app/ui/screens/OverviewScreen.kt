package com.budgetpilot.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.budgetpilot.app.data.DashboardSnapshot
import com.budgetpilot.app.ui.theme.AlertRed
import com.budgetpilot.app.ui.theme.BorderHairline
import com.budgetpilot.app.ui.theme.BrandGreen
import com.budgetpilot.app.ui.theme.InkPrimary
import com.budgetpilot.app.ui.theme.InkSecondary
import com.budgetpilot.app.ui.theme.SurfaceTint

@Composable
fun OverviewScreen(
    snap: DashboardSnapshot,
    isBusy: Boolean,
    onGenerateSummary: () -> Unit,
    onSpeakText: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onJumpToTab: (Int) -> Unit,
) {
    val an = snap.analytics
    val dc = snap.debtComparison
    val totalInv = snap.investments.sumOf { it.balance }
    val netWorth = totalInv - dc.totalDebt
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

                Spacer(Modifier.height(18.dp))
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
            }
        }

        item { Spacer(Modifier.height(84.dp)) }
    }
}
