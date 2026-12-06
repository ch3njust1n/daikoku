package com.budgetpilot.app.notifications

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.budgetpilot.app.ai.GeminiClient
import com.budgetpilot.app.data.BudgetPilotDbHelper
import java.time.LocalDate
import java.util.concurrent.TimeUnit

class DailySummaryWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    companion object {
        private const val WORK_NAME = "budgetpilot_daily_summary"

        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<DailySummaryWorker>(24, TimeUnit.HOURS).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                req,
            )
        }
    }

    override suspend fun doWork(): Result {
        val db = BudgetPilotDbHelper.getInstance(applicationContext)
        val settings = db.getSettings()
        if (!settings.dailySummaryEnabled) return Result.success()

        // Auto-sync Plaid if connected
        if (settings.plaidAccessToken.isNotBlank() && settings.plaidClientId.isNotBlank() && settings.plaidSecret.isNotBlank()) {
            val res = com.budgetpilot.app.data.PlaidClient.syncBankData(db, settings)
            if (res.ok && res.newCursor != settings.plaidCursor) {
                db.saveSettings(settings.copy(plaidCursor = res.newCursor))
            }
        }

        // Optional background IMAP pull before summarizing
        if (settings.emailEnabled && settings.emailUsername.isNotBlank() && settings.emailPassword.isNotBlank()) {
            ImapEmailScraper.syncNow(applicationContext, db)
        }

        val snap = db.buildSnapshot()
        val (summary, modelUsed) = GeminiClient.generateDailySummary(snap, settings)
        val today = LocalDate.now().toString()
        db.addDailySummary(today, summary, modelUsed)
        if (settings.localAlertsEnabled) {
            LocalAlertNotifier.sendNotification(
                applicationContext,
                LocalAlertNotifier.CHANNEL_SUMMARIES,
                "Daikoku Daily Briefing ($today)",
                summary,
                urgent = false,
            )
        }
        return Result.success()
    }
}
