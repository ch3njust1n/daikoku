package com.budgetpilot.app

import com.budgetpilot.app.ai.CoachActionEngine
import com.budgetpilot.app.data.CategoryBudget
import com.budgetpilot.app.data.DebtAccount
import com.budgetpilot.app.data.FinancialGoal
import com.budgetpilot.app.data.TransactionItem
import com.budgetpilot.app.data.UserProfile
import com.budgetpilot.app.engine.AnalyticsEngine
import com.budgetpilot.app.engine.FinanceEngine
import com.budgetpilot.app.notifications.CardAlertParser
import com.budgetpilot.app.notifications.ParsedCardAlert
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate

class BudgetPilotEnginesTest {

    @Test
    fun paycheckCalculatorMatches135kCaliforniaSingleBiweekly() {
        val pc = FinanceEngine.calculatePaycheck(
            UserProfile(grossAnnual = 135000.0, state = "CA", filingStatus = "single", payFrequency = "biweekly")
        )
        assertEquals(5192.31, pc.grossPerPaycheck, 0.05)
        assertEquals(3591.15, pc.netPerPaycheck, 1.0)
        assertEquals(321.92, pc.socialSecurityPerCheck, 0.05)
        assertTrue(pc.extraPaychecksAnnual > 7100.0)
    }

    @Test
    fun avalancheSavesMoreInterestThanMinimumsAndSnowball() {
        val debts = listOf(
            DebtAccount(1, "High APR Card", "Credit Card", 12000.0, 25.0, 300.0),
            DebtAccount(2, "Small Card", "Credit Card", 2500.0, 14.0, 75.0),
            DebtAccount(3, "Personal Loan", "Personal Loan", 6000.0, 10.5, 180.0),
        )
        val cmp = FinanceEngine.compareDebtStrategies(debts, extraMonthly = 1200.0)
        assertTrue(cmp.avalanche.totalInterest < cmp.minimumsOnly.totalInterest)
        assertTrue(cmp.avalanche.totalInterest <= cmp.snowball.totalInterest)
        assertTrue(cmp.avalanche.months < cmp.minimumsOnly.months)
    }

    @Test
    fun rentAffordabilityTiersAreMonotonic() {
        val pc = FinanceEngine.calculatePaycheck(UserProfile(grossAnnual = 135000.0, state = "CA"))
        val debts = listOf(DebtAccount(1, "Card", "Credit Card", 16462.34, 24.99, 410.0))
        val rent = FinanceEngine.calculateRentAffordability(pc, debts, 1800.0, 175.0, 800.0, 500.0)
        assertTrue(rent.debtCrusherRent <= rent.balancedRent)
        assertTrue(rent.balancedRent <= rent.hardCeilingRent)
    }

    @Test
    fun ridgeRegressionDetectsWeekendSpendingLift() {
        val today = LocalDate.of(2026, 12, 15)
        val txs = (0 until 30).map { offset ->
            val d = today.minusDays(offset.toLong())
            val isWk = d.dayOfWeek == DayOfWeek.FRIDAY || d.dayOfWeek == DayOfWeek.SATURDAY || d.dayOfWeek == DayOfWeek.SUNDAY
            TransactionItem(
                date = d.toString(),
                merchant = "Dining Spot",
                category = "Dining Out",
                amount = if (isWk) 60.0 else 15.0,
            )
        }
        val budgets = listOf(CategoryBudget("Dining Out", 250.0, "discretionary"))
        val debts = listOf(DebtAccount(1, "Card", "Credit Card", 8000.0, 24.0, 240.0))
        val an = AnalyticsEngine.runAnalytics(txs, budgets, debts, UserProfile(extraDebtPayment = 500.0), asOf = today)
        assertTrue("Expected positive weekend lift, got ${an.weekendLiftDaily}", an.weekendLiftDaily > 25.0)
        assertTrue(an.recommendations.isNotEmpty())
        assertTrue(an.recommendations.first().debtMonthsSaved > 0)
    }

    @Test
    fun cardAlertParserSeparatesDailyBalanceFromPurchases() {
        val balanceAlert = CardAlertParser.parse(
            "Your Chase daily balance alert",
            "Your current balance is $16,462.34 on account ending in 4242. Log in to review recent transactions.",
        )
        assertTrue(balanceAlert is ParsedCardAlert.BalanceUpdate)
        assertEquals(16462.34, (balanceAlert as ParsedCardAlert.BalanceUpdate).balance, 0.01)
        assertEquals("4242", balanceAlert.cardLast4)

        val purchaseAlert = CardAlertParser.parse(
            "Chase Alert",
            "You made a $24.75 transaction with TRADER JOE'S on your card ending in 4242.",
        )
        assertTrue(purchaseAlert is ParsedCardAlert.Purchase)
        val p = purchaseAlert as ParsedCardAlert.Purchase
        assertEquals(24.75, p.amount, 0.01)
        assertEquals("Groceries", p.category)
        assertEquals("4242", p.cardLast4)
    }

    @Test
    fun goalsTightenSpendingAndAccountForInflation() {
        val today = LocalDate.of(2026, 12, 1)
        val budgets = listOf(CategoryBudget("Dining Out", 600.0, "discretionary"))
        val profile = UserProfile(annualInflationPct = 4.0)
        val noGoal = AnalyticsEngine.runAnalytics(emptyList(), budgets, emptyList(), profile, emptyList(), asOf = today)
        val goals = listOf(FinancialGoal(1, "Emergency Fund", 3600.0, 0.0, "2027-12-01"))
        val withGoal = AnalyticsEngine.runAnalytics(emptyList(), budgets, emptyList(), profile, goals, asOf = today)

        assertTrue(withGoal.monthlyGoalConstraint > 300.0) // inflation-adjusted above nominal $300/mo
        assertTrue(withGoal.dailySafeToSpend < noGoal.dailySafeToSpend)
        assertTrue(withGoal.projected12MoNominal > withGoal.projected12MoReal)
        assertTrue(withGoal.annualInflationDrag > 0.0)
    }

    @Test
    fun coachActionAndWidgetParserExtractsBlocks() {
        val raw = "Done!<APP_ACTION>{\"action\":\"set_candidate_rent\",\"rent\":1700}</APP_ACTION>" +
            "<UI_WIDGET>{\"type\":\"metric_grid\",\"title\":\"Rent\",\"items\":[]}</UI_WIDGET>"
        val parsed = CoachActionEngine.parseModelResponse(raw)
        assertEquals("Done!", parsed.cleanText)
        assertEquals(1, parsed.rawActions.size)
        assertTrue(parsed.rawActions[0].contains("1700"))
        assertTrue(parsed.widgetJson.contains("metric_grid"))
    }
}
