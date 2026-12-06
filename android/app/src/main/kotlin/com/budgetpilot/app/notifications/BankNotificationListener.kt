package com.budgetpilot.app.notifications

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.budgetpilot.app.data.BudgetPilotDbHelper
import com.budgetpilot.app.data.TransactionItem
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate

class BankNotificationListener : NotificationListenerService() {

    companion object {
        // Common Android banking, card, wallet, and payment app package prefixes/names
        private val WATCHED_PACKAGES = setOf(
            "com.chase.sig.android",
            "com.google.android.apps.walletnfcrel",
            "com.americanexpress.android.acctsvcs.us",
            "com.konylabs.capitalone",
            "com.infonow.bofa",
            "com.citi.citimobile",
            "com.discoverfinancial.mobile",
            "com.wf.wellsfargomobile",
            "com.venmo",
            "com.squareup.cash",
            "com.paypal.android.p2pmobile",
            "com.google.android.gm", // Gmail alerts from Chase/cards
        )

        private val BANK_TEXT_HINTS = listOf(
            "chase", "american express", "amex", "capital one", "bank of america",
            "citi", "discover", "wells fargo", "google wallet", "card ending", "venmo",
        )

        fun isListenerEnabled(context: Context): Boolean {
            val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners") ?: return false
            val target = ComponentName(context, BankNotificationListener::class.java).flattenToString()
            return flat.contains(target) || flat.contains(context.packageName)
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notif = sbn?.notification ?: return
        val pkg = sbn.packageName ?: return
        // Ignore our own BudgetPilot notifications to prevent loops!
        if (pkg == packageName) return

        val extras = notif.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val combinedLower = "$title $text".lowercase()

        val isWatchedApp = pkg in WATCHED_PACKAGES
        val hasBankHint = BANK_TEXT_HINTS.any { it in combinedLower }
        if (!isWatchedApp && !hasBankHint) return
        // For Gmail notifications, require a bank/card hint so normal emails are skipped
        if (pkg == "com.google.android.gm" && !hasBankHint) return

        val parsed = CardAlertParser.parse(title, text, sourceLabel = "android_notif") ?: return
        val db = BudgetPilotDbHelper.getInstance(applicationContext)

        // Deduplicate by (package + postTime bucket + title/text hash) so notification updates never double-count
        val dedupKey = "notif:$pkg:${sbn.postTime / 60_000}:${combinedLower.hashCode()}"
        if (db.isAlertProcessed(dedupKey)) return

        when (parsed) {
            is ParsedCardAlert.Purchase -> {
                val txDate = parsed.date.ifBlank { LocalDate.now().toString() }.take(10)
                if (!db.hasSimilarTransaction(txDate, parsed.amount, windowDays = 2)) {
                    val tx = db.addTransaction(
                        TransactionItem(
                            date = txDate,
                            merchant = parsed.merchant,
                            category = parsed.category,
                            amount = parsed.amount,
                            txType = "expense",
                            source = "live_alert",
                            notes = parsed.notes,
                        )
                    )
                    db.markAlertProcessed(dedupKey, "purchase", "$${tx.amount} at ${tx.merchant}")
                    val snap = db.buildSnapshot()
                    LocalAlertNotifier.notifyForPurchase(applicationContext, db, tx, snap.analytics)
                    com.budgetpilot.app.widget.DailySpendWidgetProvider.updateAll(applicationContext)
                    forwardLivePurchaseToServer(db, tx)
                } else {
                    db.markAlertProcessed(dedupKey, "purchase_dedup", "$${parsed.amount} at ${parsed.merchant}")
                }
            }
            is ParsedCardAlert.BalanceUpdate -> {
                var matchedName: String? = null
                if (parsed.cardLast4.isNotBlank()) {
                    val match = db.listDebts().firstOrNull { parsed.cardLast4 in it.name }
                    if (match != null) {
                        db.updateDebtBalance(match.id, parsed.balance)
                        matchedName = match.name
                    }
                }
                db.markAlertProcessed(dedupKey, "balance", "Balance $${parsed.balance} (${parsed.cardLast4})")
                val msg = if (matchedName != null) {
                    "Updated $matchedName balance to $${"%.2f".format(parsed.balance)} (not counted as new spending)."
                } else {
                    "Detected balance alert $${"%.2f".format(parsed.balance)} (card ${parsed.cardLast4.ifBlank { "N/A" }}). Add last 4 digits to your debt name to auto-sync."
                }
                db.logAlert("Card Balance Alert Detected", msg, "default", "notification")
            }
        }
    }

    private fun forwardLivePurchaseToServer(db: BudgetPilotDbHelper, tx: TransactionItem) {
        val s = db.getSettings()
        val baseUrl = s.cdcServerUrl.trim().trimEnd('/')
        if (baseUrl.isBlank()) return
        Thread {
            runCatching {
                val conn = (URL("$baseUrl/api/transactions").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 6_000
                    readTimeout = 8_000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    if (s.cdcToken.isNotBlank()) setRequestProperty("X-Webhook-Token", s.cdcToken.trim())
                }
                try {
                    val payload = JSONObject()
                        .put("date", tx.date)
                        .put("merchant", tx.merchant)
                        .put("category", tx.category)
                        .put("amount", tx.amount)
                        .put("tx_type", tx.txType)
                        .put("source", "live_alert")
                        .put("notes", tx.notes)
                        .toString()
                    conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                    conn.responseCode
                } finally {
                    conn.disconnect()
                }
            }
        }.start()
    }
}
