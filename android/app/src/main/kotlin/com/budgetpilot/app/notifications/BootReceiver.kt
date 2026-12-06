package com.budgetpilot.app.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.budgetpilot.app.data.BudgetPilotDbHelper

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val settings = BudgetPilotDbHelper.getInstance(context).getSettings()
        if (settings.cdcEnabled && settings.cdcServerUrl.isNotBlank()) {
            CdcSyncService.start(context)
        }
    }
}
