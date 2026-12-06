package com.budgetpilot.app.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.budgetpilot.app.MainActivity
import com.budgetpilot.app.R
import com.budgetpilot.app.data.BudgetPilotDbHelper
import com.budgetpilot.app.data.SpendingAnalyticsResult
import com.budgetpilot.app.data.TransactionItem
import java.util.concurrent.atomic.AtomicInteger

object LocalAlertNotifier {
    const val CHANNEL_PURCHASES = "budgetpilot_purchases"
    const val CHANNEL_SUMMARIES = "budgetpilot_summaries"
    private val notifIdGen = AtomicInteger(1000)

    fun ensureChannels(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_PURCHASES,
                "Real-Time Purchase Alerts",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "Instant budget & regression feedback after every card purchase"
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_SUMMARIES,
                "Daily AI Financial Briefings",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "Daily Gemini spending & debt progress summaries"
            }
        )
    }

    fun hasNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else true
    }

    fun sendNotification(
        context: Context,
        channelId: String,
        title: String,
        body: String,
        urgent: Boolean = false,
    ): Boolean {
        ensureChannels(context)
        if (!hasNotificationPermission(context)) return false
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            context, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(if (urgent) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pi)

        return try {
            NotificationManagerCompat.from(context).notify(notifIdGen.incrementAndGet(), builder.build())
            true
        } catch (_: SecurityException) {
            false
        }
    }

    fun notifyForPurchase(
        context: Context,
        db: BudgetPilotDbHelper,
        tx: TransactionItem,
        analytics: SpendingAnalyticsResult,
    ) {
        val settings = db.getSettings()
        val catInfo = analytics.categoryForecasts.firstOrNull { it.category == tx.category }
        var priority = "default"
        val budgetLine = if (catInfo != null && catInfo.budgetLimit > 0.0) {
            when {
                catInfo.actualMtd > catInfo.budgetLimit -> {
                    priority = "urgent"
                    "${tx.category}: $${"%.2f".format(catInfo.actualMtd)} / $${catInfo.budgetLimit.toInt()} (OVER BUDGET by $${"%.2f".format(catInfo.actualMtd - catInfo.budgetLimit)}!)"
                }
                catInfo.projectedEom > catInfo.budgetLimit * 1.12 || catInfo.pctUsed >= 80.0 -> {
                    priority = "high"
                    "${tx.category}: $${"%.2f".format(catInfo.actualMtd)} / $${catInfo.budgetLimit.toInt()} (regression projects $${catInfo.projectedEom.toInt()} EOM)"
                }
                else -> "${tx.category}: $${"%.2f".format(catInfo.actualMtd)} / $${catInfo.budgetLimit.toInt()} (${catInfo.pctUsed.toInt()}% used — on track)"
            }
        } else {
            "Category: ${tx.category}"
        }

        val title = "Spent $${"%.2f".format(tx.amount)} at ${tx.merchant}"
        val body = "$budgetLine\nDaily Safe-to-Spend: $${"%.2f".format(analytics.dailySafeToSpend)}/day (Today: $${"%.2f".format(analytics.todaySpend)})"

        db.logAlert(title, body, priority, tx.source)

        val shouldPush = settings.localAlertsEnabled &&
            (settings.alertMode == "every_purchase" || priority == "high" || priority == "urgent")
        if (shouldPush) {
            sendNotification(context, CHANNEL_PURCHASES, title, body, urgent = priority != "default")
        }
    }
}
