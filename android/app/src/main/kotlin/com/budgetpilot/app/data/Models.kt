package com.budgetpilot.app.data

data class UserProfile(
    val payType: String = "salary", // salary | hourly
    val grossAnnual: Double = 135000.0,
    val hourlyRate: Double = 64.90,
    val hoursPerWeek: Double = 40.0,
    val payFrequency: String = "biweekly", // weekly | biweekly | semimonthly | monthly
    val filingStatus: String = "single", // single | married_joint | head_of_household | married_separate
    val state: String = "CA",
    val localTaxPct: Double = 0.0,
    val retirement401kPct: Double = 0.0,
    val healthPerPaycheck: Double = 0.0,
    val hsaPerPaycheck: Double = 0.0,
    val posttaxPerPaycheck: Double = 0.0,
    val targetCity: String = "California",
    val candidateRent: Double = 1800.0,
    val utilitiesMonthly: Double = 175.0,
    val nonRentEssentials: Double = 800.0,
    val extraDebtPayment: Double = 1500.0,
    val debtStrategy: String = "avalanche",
    val annualInflationPct: Double = 3.0,
    val isDemoData: Boolean = false,
)

data class FinancialGoal(
    val id: Long = 0,
    val name: String,
    val targetAmount: Double,
    val savedAmount: Double = 0.0,
    val targetDate: String, // YYYY-MM-DD
    val monthlyRequired: Double = 0.0,
    val inflationAdjustedTarget: Double = 0.0,
)

data class DebtAccount(
    val id: Long = 0,
    val name: String,
    val category: String = "Credit Card",
    val balance: Double,
    val apr: Double,
    val minPayment: Double,
    val dueDay: Int = 15,
)

data class CategoryBudget(
    val category: String,
    val monthlyLimit: Double,
    val kind: String = "discretionary", // essential | discretionary
)

data class TransactionItem(
    val id: Long = 0,
    val date: String, // YYYY-MM-DD
    val merchant: String,
    val category: String,
    val amount: Double,
    val txType: String = "expense",
    val source: String = "manual", // manual | notification | email_alert | demo
    val notes: String = "",
)

data class ChatMessage(
    val id: Long = 0,
    val role: String, // user | assistant
    val content: String,
    val model: String = "",
    val createdAt: String = "",
    val widgetJson: String = "",
    val actionsApplied: String = "",
    val artifactsJson: String = "",
)

data class ChatThread(
    val id: Long,
    val title: String,
    val messageCount: Int = 0,
    val updatedAt: String = "",
)

data class ChatAttachmentDraft(
    val name: String,
    val mimeType: String,
    val sizeBytes: Long,
    val dataBase64: String,
)

data class WeeklyAnomaly(
    val type: String,
    val severity: String, // high | medium | watch
    val category: String,
    val title: String,
    val detail: String,
    val monthlyImpact: Double,
)

data class WeeklyCategorySpend(
    val category: String,
    val thisWeek: Double,
    val baselineWeeklyAvg: Double,
    val txCount: Int,
    val status: String, // normal | elevated | abnormal
)

data class WeeklyReportSummary(
    val weekStart: String,
    val weekEnd: String,
    val totalSpent: Double,
    val baselineWeeklyAvg: Double,
    val monthlyDriftDollars: Double,
    val debtFreeDelayMonths: Int,
    val extraInterestCost: Double,
    val status: String, // on_track | watch | off_track
    val summaryText: String,
    val anomalies: List<WeeklyAnomaly> = emptyList(),
    val categories: List<WeeklyCategorySpend> = emptyList(),
)

data class DailySummary(
    val id: Long = 0,
    val summaryDate: String,
    val content: String,
    val model: String = "",
    val createdAt: String = "",
)

data class AlertLog(
    val id: Long = 0,
    val title: String,
    val message: String,
    val priority: String, // default | high | urgent
    val source: String,
    val createdAt: String,
)

data class AppSettings(
    val geminiApiKey: String = "",
    val geminiModel: String = "gemini-4-hydrogen",
    val geminiThinkingLevel: String = "AUTO",
    val localAlertsEnabled: Boolean = true,
    val alertMode: String = "every_purchase", // every_purchase | warnings_only
    val dailySummaryEnabled: Boolean = true,
    val plaidEnv: String = "production", // production | sandbox
    val plaidClientId: String = "",
    val plaidSecret: String = "",
    val plaidAccessToken: String = "",
    val plaidLinkToken: String = "",
    val plaidCursor: String = "",
    val plaidInstitutionName: String = "",
    val cdcEnabled: Boolean = false,
    val cdcServerUrl: String = "http://justins-macbook-air.tail6f17e9.ts.net:8765",
    val cdcToken: String = "",
    val cdcLastSeq: Long = 0L,
    val emailEnabled: Boolean = false,
    val emailImapHost: String = "imap.gmail.com",
    val emailUsername: String = "",
    val emailPassword: String = "",
    val emailLookbackDays: Int = 7,
    val emailSenderFilter: String = "chase,americanexpress,amex,capitalone,bankofamerica,citi,discover,wellsfargo,alerts",
)

// Computed Engine Outputs
data class PaycheckResult(
    val grossAnnual: Double,
    val grossPerPaycheck: Double,
    val netAnnual: Double,
    val netPerPaycheck: Double,
    val monthlyNetAvg: Double,
    val monthlyNetBudgetBase: Double,
    val extraPaychecksAnnual: Double,
    val effectiveTaxRatePct: Double,
    val takeHomePct: Double,
    val federalMarginalPct: Double,
    val stateMarginalPct: Double,
    val periodsPerYear: Int,
    val federalPerCheck: Double,
    val statePerCheck: Double,
    val stateSdiPerCheck: Double,
    val localPerCheck: Double,
    val socialSecurityPerCheck: Double,
    val medicarePerCheck: Double,
    val pretax401kPerCheck: Double,
    val pretaxBenefitsPerCheck: Double,
    val posttaxPerCheck: Double,
)

data class TimelinePoint(
    val month: Int,
    val label: String,
    val balance: Double,
)

data class DebtPayoffMilestone(
    val name: String,
    val apr: Double,
    val initialBalance: Double,
    val paidOffMonth: Int,
    val paidOffDate: String,
    val interestPaid: Double,
)

data class DebtSimulationResult(
    val strategy: String,
    val extraMonthly: Double,
    val totalInitialDebt: Double,
    val totalMinimums: Double,
    val months: Int,
    val payoffDate: String,
    val totalInterest: Double,
    val debtFree: Boolean,
    val payoffOrder: List<DebtPayoffMilestone>,
    val timeline: List<TimelinePoint>,
)

data class DebtComparisonResult(
    val totalDebt: Double,
    val totalMinimums: Double,
    val weightedAprPct: Double,
    val realWeightedAprPct: Double, // Fisher inflation-adjusted APR
    val monthlyInterestBurn: Double,
    val extraMonthly: Double,
    val minimumsOnly: DebtSimulationResult,
    val avalanche: DebtSimulationResult,
    val snowball: DebtSimulationResult,
    val interestSavedVsMinimums: Double,
    val monthsSavedVsMinimums: Int,
    val inflationAdjustedInterestAvalanche: Double, // Present value of interest in today's dollars
)

data class RentAffordabilityResult(
    val debtCrusherRent: Double,
    val balancedRent: Double,
    val hardCeilingRent: Double,
    val classic30GrossRent: Double,
    val candidateRent: Double,
    val utilities: Double,
    val allInHousing: Double,
    val pctOfNet: Double,
    val monthlySurplus: Double,
    val extraForDebt: Double,
    val verdict: String, // crusher | healthy | caution | tight | danger
    val verdictLabel: String,
    val verdictNote: String,
    val debtFreeDate: String,
    val debtFreeMonths: Int,
    val monthsFasterAtCrusher: Int,
    val interestSavedAtCrusher: Double,
)

data class CategoryForecast(
    val category: String,
    val kind: String,
    val actualMtd: Double,
    val budgetLimit: Double,
    val dailyBurnRate: Double,
    val projectedEom: Double,
    val projectedVariance: Double,
    val pctUsed: Double,
    val rSquared: Double,
    val status: String, // on_track | watch | over_pace | unbudgeted
)

data class OptimizationRecommendation(
    val category: String,
    val currentProjected: Double,
    val budgetLimit: Double,
    val suggestedMonthlyCut: Double,
    val cutPct: Int,
    val reason: String,
    val debtMonthsSaved: Int,
    val debtInterestSaved: Double,
    val newDebtFreeDate: String,
)

data class DailySpendPoint(
    val date: String,
    val discretionary: Double,
    val total: Double,
    val isWeekend: Boolean,
)

data class SpendingAnalyticsResult(
    val asOf: String,
    val dayOfMonth: Int,
    val daysInMonth: Int,
    val daysRemaining: Int,
    val todaySpend: Double,
    val last7dSpend: Double,
    val mtdTotalSpend: Double,
    val totalMonthlyBudget: Double,
    val projectedEomTotal: Double,
    val projectedEomVariance: Double,
    val monthlyGoalConstraint: Double,
    val dailySafeToSpend: Double,
    val annualInflationPct: Double,
    val projected12MoNominal: Double,
    val projected12MoReal: Double,
    val annualInflationDrag: Double,
    val sampleDays: Int,
    val rSquared: Double,
    val rmseDaily: Double,
    val baseDailyBurn: Double,
    val trendDelta: Double,
    val weekendLiftDaily: Double,
    val postPaydayLiftDaily: Double,
    val equation: String,
    val behavioralInsights: List<String>,
    val categoryForecasts: List<CategoryForecast>,
    val recommendations: List<OptimizationRecommendation>,
    val combinedMonthlySavings: Double,
    val combinedMonthsSaved: Int,
    val combinedInterestSaved: Double,
    val dailySeries: List<DailySpendPoint>,
)

data class PlaidItem(
    val id: Long = 0,
    val institutionName: String,
    val itemType: String = "bank", // bank | student_loans | brokerage
    val accessToken: String,
    val cursor: String = "",
    val lastSynced: String = "",
)

data class InvestmentAccount(
    val id: Long = 0,
    val accountName: String,
    val institutionName: String = "",
    val accountType: String = "brokerage",
    val balance: Double = 0.0,
    val costBasis: Double = 0.0,
    val holdingsCount: Int = 0,
    val updatedAt: String = "",
)

data class CustomEstimateItem(
    val name: String,
    val amount: Double,
)

data class SavedPayoffPlan(
    val strategy: String = "avalanche",
    val grossAnnual: Double = 135000.0,
    val extraMonthly: Double = 0.0,
    val monthlyDebtBudget: Double = 0.0,
    val estRent: Double = 2200.0,
    val estUtilities: Double = 175.0,
    val estFood: Double = 650.0,
    val estOtherLiving: Double = 600.0,
    val estSavings: Double = 400.0,
    val estInvest: Double = 300.0,
    val equityShares: Double = 0.0,
    val equitySharePrice: Double = 0.0,
    val lumpSum: Double = 0.0,
    val years: Int = 5,
    val expectedReturnPct: Double = 8.0,
    val inflationPct: Double = 3.0,
    val realDollars: Boolean = true,
    val customItems: List<CustomEstimateItem> = emptyList(),
    val debtFreeDate: String = "",
    val cardsPaidDate: String = "",
    val savedAt: String = "",
)

data class DashboardSnapshot(
    val profile: UserProfile,
    val paycheck: PaycheckResult,
    val rent: RentAffordabilityResult,
    val debts: List<DebtAccount>,
    val debtComparison: DebtComparisonResult,
    val goals: List<FinancialGoal>,
    val budgets: List<CategoryBudget>,
    val analytics: SpendingAnalyticsResult,
    val transactions: List<TransactionItem>,
    val chatMessages: List<ChatMessage>,
    val dailySummaries: List<DailySummary>,
    val alertLogs: List<AlertLog>,
    val settings: AppSettings,
    val plaidItems: List<PlaidItem> = emptyList(),
    val investments: List<InvestmentAccount> = emptyList(),
)
