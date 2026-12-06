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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.budgetpilot.app.data.DashboardSnapshot
import com.budgetpilot.app.ui.theme.BorderHairline
import com.budgetpilot.app.ui.theme.BrandGreen
import com.budgetpilot.app.ui.theme.InkPrimary
import com.budgetpilot.app.ui.theme.InkSecondary
import com.budgetpilot.app.ui.theme.SurfaceTint
import com.budgetpilot.app.ui.theme.SurfaceWhite
import java.time.LocalDate
import java.time.temporal.ChronoUnit

data class RecurringCharge(
    val name: String,
    val category: String,
    val frequency: String,
    val dueDay: Int,
    val amount: Double,
    val daysUntilDue: Int,
    val isDebt: Boolean,
)

fun detectRecurringCharges(snap: DashboardSnapshot): List<RecurringCharge> {
    val today = LocalDate.now()
    val out = mutableListOf<RecurringCharge>()

    fun daysUntil(dueDay: Int): Int {
        val clampedCur = dueDay.coerceIn(1, today.lengthOfMonth())
        val thisMonth = today.withDayOfMonth(clampedCur)
        val next = if (!thisMonth.isBefore(today)) {
            thisMonth
        } else {
            val nm = today.plusMonths(1)
            nm.withDayOfMonth(dueDay.coerceIn(1, nm.lengthOfMonth()))
        }
        return ChronoUnit.DAYS.between(today, next).toInt().coerceAtLeast(0)
    }

    // 1. Recurring transactions (Subscriptions, Utilities, Insurance, or merchants seen 2+ times)
    val recurringCats = setOf("Subscriptions", "Utilities", "Insurance", "Housing & Rent")
    val byMerchant = snap.transactions
        .filter { it.txType.equals("expense", ignoreCase = true) && it.merchant.isNotBlank() }
        .groupBy { it.merchant.trim().lowercase() }

    for ((_, list) in byMerchant) {
        val sample = list.first()
        if (list.size >= 2 || sample.category in recurringCats) {
            val avg = list.map { it.amount }.average()
            val lastDay = runCatching { LocalDate.parse(list.maxOf { it.date }.take(10)).dayOfMonth }.getOrDefault(15)
            out += RecurringCharge(
                name = sample.merchant.trim(),
                category = sample.category,
                frequency = "Monthly",
                dueDay = lastDay,
                amount = avg,
                daysUntilDue = daysUntil(lastDay),
                isDebt = false,
            )
        }
    }

    // 2. Debt minimum payments (Credit cards & Nelnet student loans)
    for (d in snap.debts) {
        if (d.minPayment > 0.01) {
            out += RecurringCharge(
                name = d.name,
                category = d.category,
                frequency = "Monthly Min",
                dueDay = d.dueDay,
                amount = d.minPayment,
                daysUntilDue = daysUntil(d.dueDay),
                isDebt = true,
            )
        }
    }

    return out.sortedWith(compareBy<RecurringCharge> { it.daysUntilDue }.thenByDescending { it.amount })
}

@Composable
fun RecurringScreen(snap: DashboardSnapshot) {
    val charges = remember(snap.transactions, snap.debts) { detectRecurringCharges(snap) }
    var tab by remember { mutableIntStateOf(0) } // 0 = Upcoming, 1 = All
    var search by remember { mutableStateOf("") }

    val next7 = charges.filter { it.daysUntilDue in 0..7 }
    val next7Total = next7.sumOf { it.amount }
    val yearlyTotal = charges.sumOf { it.amount } * 12.0
    val today = LocalDate.now()

    val filteredAll = if (search.isBlank()) {
        charges.sortedByDescending { it.amount }
    } else {
        val q = search.trim().lowercase()
        charges.filter { it.name.lowercase().contains(q) || it.category.lowercase().contains(q) }
            .sortedByDescending { it.amount }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item { Spacer(Modifier.height(4.dp)) }

        // Segmented Upcoming | All toggle
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(SurfaceTint)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                listOf("Upcoming", "All (${charges.size})").forEachIndexed { idx, label ->
                    val selected = tab == idx
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(9.dp))
                            .background(if (selected) SurfaceWhite else Color.Transparent)
                            .clickable { tab = idx }
                            .padding(vertical = 9.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) InkPrimary else InkSecondary,
                        )
                    }
                }
            }
        }

        if (tab == 0) {
            // Coming Up 14-Day Calendar Card (Rocket Money Mobile style)
            item {
                SectionCard {
                    Text("Coming Up", style = MaterialTheme.typography.titleLarge, color = InkPrimary)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "You have ${next7.size} recurring charges for ${fmtMoney(next7Total)} in the next 7 days.",
                        style = MaterialTheme.typography.bodySmall,
                        color = InkSecondary,
                    )
                    Spacer(Modifier.height(14.dp))

                    val startOfWeek = today.minusDays((today.dayOfWeek.value % 7).toLong()) // Sunday
                    val dayHeaders = listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(SurfaceTint)
                            .padding(vertical = 12.dp, horizontal = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(Modifier.fillMaxWidth()) {
                            dayHeaders.forEach { d ->
                                Text(
                                    d,
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = InkSecondary,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                )
                            }
                        }
                        for (week in 0..1) {
                            Row(Modifier.fillMaxWidth()) {
                                for (dow in 0..6) {
                                    val cellDate = startOfWeek.plusDays((week * 7 + dow).toLong())
                                    val isToday = cellDate == today
                                    val dueCount = charges.count { it.dueDay == cellDate.dayOfMonth }
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(32.dp)
                                                .clip(CircleShape)
                                                .background(if (isToday) BrandGreen else Color.Transparent),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                cellDate.dayOfMonth.toString(),
                                                fontSize = 13.sp,
                                                fontWeight = if (isToday) FontWeight.Bold else FontWeight.Medium,
                                                color = if (isToday) Color.White else InkPrimary,
                                            )
                                        }
                                        Spacer(Modifier.height(2.dp))
                                        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                            repeat(dueCount.coerceAtMost(3)) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(5.dp)
                                                        .clip(CircleShape)
                                                        .background(if (isToday) BrandGreen else ChartPalette.indigo),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Due Soon List
            item {
                SectionCard {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Due soon", style = MaterialTheme.typography.titleMedium, color = InkPrimary)
                        StatusPill("${fmtMoney(yearlyTotal)}/yr")
                    }
                    Spacer(Modifier.height(10.dp))
                    if (charges.isEmpty()) {
                        Text("No recurring charges detected yet.", style = MaterialTheme.typography.bodySmall, color = InkSecondary)
                    } else {
                        charges.take(15).forEachIndexed { idx, ch ->
                            if (idx > 0) HorizontalDivider(color = BorderHairline, modifier = Modifier.padding(vertical = 10.dp))
                            RecurringRow(ch)
                        }
                    }
                }
            }
        } else {
            // All Recurring + Search
            item {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = { Text("Search bills & subscriptions…") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            item {
                SectionCard {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("All recurring", style = MaterialTheme.typography.titleMedium, color = InkPrimary)
                        StatusPill("${fmtMoney(yearlyTotal)}/yr")
                    }
                    Spacer(Modifier.height(10.dp))
                    if (filteredAll.isEmpty()) {
                        Text("No matching recurring charges.", style = MaterialTheme.typography.bodySmall, color = InkSecondary)
                    } else {
                        filteredAll.forEachIndexed { idx, ch ->
                            if (idx > 0) HorizontalDivider(color = BorderHairline, modifier = Modifier.padding(vertical = 10.dp))
                            RecurringRow(ch)
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(84.dp)) }
    }
}

@Composable
private fun RecurringRow(ch: RecurringCharge) {
    val badgeColor = ChartPalette.slices[(ch.name.hashCode().and(0x7FFFFFFF)) % ChartPalette.slices.size]
    val dueLabel = when (ch.daysUntilDue) {
        0 -> "today"
        1 -> "tomorrow"
        else -> "in ${ch.daysUntilDue} days"
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(badgeColor.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                ch.name.firstOrNull()?.uppercase() ?: "?",
                fontWeight = FontWeight.Bold,
                color = badgeColor,
                fontSize = 15.sp,
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                ch.name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = InkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "$dueLabel • ${ch.category}",
                style = MaterialTheme.typography.bodySmall,
                color = InkSecondary,
            )
        }
        Text(
            fmtMoney(ch.amount, 2),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold,
            color = InkPrimary,
        )
    }
}
