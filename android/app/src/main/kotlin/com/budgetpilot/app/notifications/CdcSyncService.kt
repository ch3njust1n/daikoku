package com.budgetpilot.app.notifications

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.budgetpilot.app.MainActivity
import com.budgetpilot.app.R
import com.budgetpilot.app.data.BudgetPilotDbHelper
import com.budgetpilot.app.data.DebtAccount
import com.budgetpilot.app.data.TransactionItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Always-on Android ForegroundService (dataSync) that stays connected to the
 * BudgetPilot server's SQLite CDC Server-Sent Events stream (/api/cdc/stream)
 * even when the app UI is closed, applying changes locally and firing instant
 * native Android push notifications.
 */
class CdcSyncService : Service() {

    companion object {
        private const val CHANNEL_SYNC = "budgetpilot_cdc_sync"
        private const val FOREGROUND_ID = 4201

        private val _status = MutableStateFlow("Off")
        val status: StateFlow<String> = _status.asStateFlow()

        private val _statusDetail = MutableStateFlow("")
        val statusDetail: StateFlow<String> = _statusDetail.asStateFlow()

        private val _lastEventTick = MutableStateFlow(0L)
        val lastEventTick: StateFlow<Long> = _lastEventTick.asStateFlow()

        private val _remoteAgentTyping = MutableStateFlow(false)
        val remoteAgentTyping: StateFlow<Boolean> = _remoteAgentTyping.asStateFlow()

        fun setRemoteAgentTyping(typing: Boolean) {
            _remoteAgentTyping.value = typing
        }

        fun start(context: Context) {
            val intent = Intent(context, CdcSyncService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, CdcSyncService::class.java))
            _status.value = "Off"
            _statusDetail.value = ""
            _remoteAgentTyping.value = false
        }
    }

    private val running = AtomicBoolean(false)
    private var workerThread: Thread? = null
    @Volatile
    private var activeConn: HttpURLConnection? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startAsForeground("Connecting to live server...")
        if (running.compareAndSet(false, true)) {
            workerThread = Thread(::runSseLoop, "BudgetPilot-CDC-SSE").apply {
                isDaemon = true
                start()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running.set(false)
        runCatching { activeConn?.disconnect() }
        workerThread?.interrupt()
        _status.value = "Off"
        super.onDestroy()
    }

    private fun startAsForeground(statusText: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_SYNC,
                "Live Server CDC Sync",
                NotificationManager.IMPORTANCE_MIN,
            ).apply {
                description = "Keeps BudgetPilot connected for real-time server CDC push updates"
                setShowBadge(false)
            }
        )
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notif = NotificationCompat.Builder(this, CHANNEL_SYNC)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Daikoku Live Sync")
            .setContentText(statusText)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(pi)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(FOREGROUND_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(FOREGROUND_ID, notif)
        }
    }

    private fun setSyncState(badge: String, detail: String) {
        if (_status.value == badge && _statusDetail.value == detail) return
        _status.value = badge
        _statusDetail.value = detail
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val openIntent = Intent(this, MainActivity::class.java)
        val pi = PendingIntent.getActivity(this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notif = NotificationCompat.Builder(this, CHANNEL_SYNC)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Daikoku Live Sync")
            .setContentText(detail.ifBlank { badge })
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(pi)
            .build()
        nm.notify(FOREGROUND_ID, notif)
    }

    private fun runSseLoop() {
        val db = BudgetPilotDbHelper.getInstance(applicationContext)
        var backoffMs = 5_000L
        var firstAttempt = true

        while (running.get()) {
            val s = db.getSettings()
            if (!s.cdcEnabled || s.cdcServerUrl.isBlank()) {
                stopSelf()
                return
            }
            val base = s.cdcServerUrl.trim().trimEnd('/')
            val tokEnc = URLEncoder.encode(s.cdcToken.trim(), "UTF-8")
            val streamUrl = "$base/api/cdc/stream?since=${s.cdcLastSeq}&token=$tokEnc"

            try {
                if (firstAttempt) {
                    setSyncState("Connecting", "Connecting to $base...")
                    firstAttempt = false
                }
                val conn = (URL(streamUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    setRequestProperty("Accept", "text/event-stream")
                    setRequestProperty("Cache-Control", "no-cache")
                    if (s.cdcToken.isNotBlank()) setRequestProperty("X-Webhook-Token", s.cdcToken.trim())
                    connectTimeout = 10_000
                    readTimeout = 45_000 // server sends keepalive every 20s
                }
                activeConn = conn

                val code = conn.responseCode
                if (code == 401 || code == 403) {
                    conn.disconnect()
                    setSyncState("Auth Error", "Invalid or missing Server Webhook Token (HTTP $code)")
                    Thread.sleep(15_000L)
                    continue
                }
                if (code != 200) {
                    conn.disconnect()
                    setSyncState("Offline", "Server returned HTTP $code — retrying quietly")
                    Thread.sleep(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
                    continue
                }

                backoffMs = 5_000L
                setSyncState("Live", "Connected to server CDC stream")
                reconcileChatFromServer(db, base)

                BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                    var currentEvent = ""
                    val dataBuf = StringBuilder()
                    while (running.get()) {
                        val line = reader.readLine() ?: break
                        when {
                            line.startsWith(":") -> { /* keepalive */ }
                            line.startsWith("event:") -> currentEvent = line.removePrefix("event:").trim()
                            line.startsWith("data:") -> dataBuf.append(line.removePrefix("data:").trim())
                            line.isBlank() -> {
                                if (dataBuf.isNotEmpty()) {
                                    when (currentEvent) {
                                        "cdc" -> applyCdcEvent(db, dataBuf.toString())
                                        "typing", "ready" -> {
                                            val obj = runCatching { JSONObject(dataBuf.toString()) }.getOrNull()
                                            if (obj != null && obj.has("typing")) {
                                                _remoteAgentTyping.value = obj.optBoolean("typing", false)
                                            }
                                        }
                                    }
                                }
                                currentEvent = ""
                                dataBuf.clear()
                            }
                        }
                    }
                }
                conn.disconnect()
            } catch (_: InterruptedException) {
                break
            } catch (e: Exception) {
                _remoteAgentTyping.value = false
                if (!running.get()) break
                setSyncState("Offline", "Server unreachable (${e.javaClass.simpleName}) — make sure app.py is running on Mac")
                try {
                    Thread.sleep(backoffMs)
                } catch (_: InterruptedException) {
                    break
                }
                backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
            } finally {
                runCatching { activeConn?.disconnect() }
                activeConn = null
            }
        }
    }

    private fun applyCdcEvent(db: BudgetPilotDbHelper, rawJson: String) {
        val ev = runCatching { JSONObject(rawJson) }.getOrNull() ?: return
        val seq = ev.optLong("seq", 0L)
        if (seq <= 0L) return

        val dedupKey = "cdc:$seq"
        if (db.isAlertProcessed(dedupKey)) return

        val table = ev.optString("table_name")
        val op = ev.optString("op").uppercase()
        val payload = runCatching { JSONObject(ev.optString("payload_json", "{}")) }.getOrNull() ?: JSONObject()

        when (table) {
            "transactions" -> if (op == "INSERT") {
                val txDate = payload.optString("date", LocalDate.now().toString()).take(10)
                val rawMerchant = payload.optString("merchant", "Purchase").trim()
                val merchant = if (rawMerchant.equals("null", ignoreCase = true) || rawMerchant.isBlank()) "Chase Interest / Fee" else rawMerchant
                val amt = payload.optDouble("amount", 0.0)
                val txSrc = payload.optString("source", "").trim()
                val txNotes = payload.optString("notes", "Synced via CDC #$seq")
                val isEmailNoise = txSrc.equals("email_alert", ignoreCase = true) ||
                    txNotes.contains("email alert", ignoreCase = true) ||
                    txNotes.contains("balance is", ignoreCase = true)
                if (!isEmailNoise && amt > 0.0 && !db.hasTransaction(txDate, merchant, amt)) {
                    val tx = db.addTransaction(
                        TransactionItem(
                            date = txDate,
                            merchant = merchant,
                            category = payload.optString("category", "Auto"),
                            amount = amt,
                            txType = payload.optString("tx_type", "expense"),
                            source = "server_cdc",
                            notes = txNotes,
                        )
                    )
                    val snap = db.buildSnapshot()
                    LocalAlertNotifier.notifyForPurchase(applicationContext, db, tx, snap.analytics)
                }
            }
            "debts" -> when (op) {
                "INSERT", "UPDATE" -> {
                    val name = payload.optString("name", "Debt")
                    val bal = payload.optDouble("balance", 0.0)
                    val apr = payload.optDouble("apr", 20.0)
                    val minP = payload.optDouble("min_payment", 50.0)
                    val existing = db.listDebts().firstOrNull { it.name.equals(name, ignoreCase = true) }
                    if (existing != null) {
                        db.updateDebtBalance(existing.id, bal)
                    } else if (bal > 0.0) {
                        db.addDebt(DebtAccount(0, name, payload.optString("category", "Credit Card"), bal, apr, minP))
                    }
                }
                "DELETE" -> {
                    val name = payload.optString("name", "")
                    if (name.isNotBlank()) {
                        db.listDebts().firstOrNull { it.name.equals(name, ignoreCase = true) }?.let { db.deleteDebt(it.id) }
                    }
                }
            }
            "budgets" -> if (op == "UPSERT" || op == "INSERT" || op == "UPDATE") {
                val cat = payload.optString("category")
                val lim = payload.optDouble("monthly_limit", -1.0)
                if (cat.isNotBlank() && lim >= 0.0) {
                    db.upsertBudget(cat, lim, payload.optString("kind", "discretionary"))
                }
            }
            "chat_messages" -> when (op) {
                "INSERT" -> {
                    db.addSyncedChatMessage(
                        role = payload.optString("role", ""),
                        content = payload.optString("content", ""),
                        model = payload.optString("model", "synced"),
                        createdAt = payload.optString("created_at", ""),
                    )
                }
                "CLEAR" -> {
                    db.clearChat()
                }
            }
            "pending_actions" -> {
                // Triggers ViewModel to refresh pending confirmation cards live
            }
        }

        db.markAlertProcessed(dedupKey, "cdc_$table", "$op #$seq")
        db.pruneLightweightCache(35)
        val cur = db.getSettings()
        if (seq > cur.cdcLastSeq) {
            db.saveSettings(cur.copy(cdcLastSeq = seq))
        }
        com.budgetpilot.app.widget.DailySpendWidgetProvider.updateAll(applicationContext)
        _lastEventTick.value = seq
    }

    private fun reconcileChatFromServer(db: BudgetPilotDbHelper, baseUrl: String) {
        runCatching {
            val conn = (URL("$baseUrl/api/chat").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6_000
                readTimeout = 8_000
            }
            try {
                if (conn.responseCode == 200) {
                    val body = conn.inputStream.bufferedReader().readText()
                    val obj = JSONObject(body)
                    if (obj.has("agent_typing")) {
                        _remoteAgentTyping.value = obj.optBoolean("agent_typing", false)
                    }
                    val arr = obj.optJSONArray("messages")
                    if (arr != null) {
                        val added = db.syncChatMessagesFromServer(arr)
                        if (added > 0) {
                            _lastEventTick.value = System.currentTimeMillis()
                        }
                    }
                }
            } finally {
                conn.disconnect()
            }
        }
    }
}
