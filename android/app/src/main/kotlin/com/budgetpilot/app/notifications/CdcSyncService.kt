package com.budgetpilot.app.notifications

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.budgetpilot.app.MainActivity
import com.budgetpilot.app.R
import com.budgetpilot.app.data.BudgetPilotDbHelper
import com.budgetpilot.app.data.DebtAccount
import com.budgetpilot.app.data.ServerClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Network-aware Android ForegroundService (dataSync) that stays connected to the
 * Daikoku Mac server's SQLite CDC Server-Sent Events stream (/api/cdc/stream).
 *
 * Resilience features:
 * - Listens to ConnectivityManager NetworkCallback (Wi-Fi, cellular, and Tailscale VPN)
 *   to immediately drop stale sockets and reconnect in <1s on any network handoff.
 * - Uses ServerClient for automatic MagicDNS -> direct Tailscale IPv4 failover.
 * - Handles Android 15+ dataSync FGS onTimeout cleanly without crashing; MainActivity.onResume
 *   restarts the service whenever the user returns to the app.
 */
class CdcSyncService : Service() {

    companion object {
        private const val CHANNEL_SYNC = "budgetpilot_cdc_sync"
        private const val FOREGROUND_ID = 4201
        private const val ACTION_RECONNECT = "com.budgetpilot.app.action.CDC_RECONNECT"

        private val _status = MutableStateFlow("Off")
        val status: StateFlow<String> = _status.asStateFlow()

        private val _statusDetail = MutableStateFlow("")
        val statusDetail: StateFlow<String> = _statusDetail.asStateFlow()

        private val _lastEventTick = MutableStateFlow(0L)
        val lastEventTick: StateFlow<Long> = _lastEventTick.asStateFlow()

        private val _remoteAgentTyping = MutableStateFlow(false)
        val remoteAgentTyping: StateFlow<Boolean> = _remoteAgentTyping.asStateFlow()

        @Volatile
        private var serviceAlive: Boolean = false

        fun setRemoteAgentTyping(typing: Boolean) {
            _remoteAgentTyping.value = typing
        }

        fun start(context: Context) {
            val intent = Intent(context, CdcSyncService::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun ensureRunning(context: Context) {
            val s = BudgetPilotDbHelper.getInstance(context).getSettings()
            if (!s.cdcEnabled || s.cdcServerUrl.isBlank()) return
            if (!serviceAlive || _status.value == "Off") {
                start(context)
            } else if (_status.value != "Live") {
                reconnectNow(context)
            }
        }

        fun reconnectNow(context: Context) {
            val s = BudgetPilotDbHelper.getInstance(context).getSettings()
            if (!s.cdcEnabled || s.cdcServerUrl.isBlank()) return
            val intent = Intent(context, CdcSyncService::class.java).apply {
                action = ACTION_RECONNECT
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, CdcSyncService::class.java))
            serviceAlive = false
            _status.value = "Off"
            _statusDetail.value = ""
            _remoteAgentTyping.value = false
        }
    }

    private val running = AtomicBoolean(false)
    private val reconnectRequested = AtomicBoolean(false)
    private val sleepLock = ReentrantLock()
    private val sleepCond = sleepLock.newCondition()
    private var workerThread: Thread? = null
    @Volatile
    private var activeConn: HttpURLConnection? = null
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        serviceAlive = true
        registerNetworkMonitor()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        serviceAlive = true
        startAsForeground(if (_status.value == "Live") "Connected to live server" else "Connecting to live server...")
        if (running.compareAndSet(false, true)) {
            workerThread = Thread(::runSseLoop, "Daikoku-CDC-SSE").apply {
                isDaemon = true
                start()
            }
        } else if (intent?.action == ACTION_RECONNECT) {
            nudgeReconnect()
        }
        return START_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15+ 6-hour dataSync FGS timeout: stop cleanly without crashing;
        // MainActivity.onResume() restarts immediately when user opens the app.
        stopSelf()
    }

    override fun onDestroy() {
        serviceAlive = false
        running.set(false)
        unregisterNetworkMonitor()
        runCatching { activeConn?.disconnect() }
        sleepLock.withLock { sleepCond.signalAll() }
        workerThread?.interrupt()
        _status.value = "Off"
        _remoteAgentTyping.value = false
        super.onDestroy()
    }

    private fun registerNetworkMonitor() {
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            connectivityManager = cm
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) // also watch Tailscale VPN!
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (_status.value != "Live") {
                        nudgeReconnect()
                    }
                }

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    // When Tailscale VPN attaches or network switches, wake up any backing-off loop
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && _status.value != "Live") {
                        nudgeReconnect()
                    }
                }

                override fun onLost(network: Network) {
                    // Tear down stale half-open socket quickly if network drops
                    if (_status.value == "Live") {
                        nudgeReconnect()
                    }
                }
            }
            networkCallback = cb
            cm.registerNetworkCallback(req, cb)
        }
    }

    private fun unregisterNetworkMonitor() {
        runCatching {
            val cm = connectivityManager
            val cb = networkCallback
            if (cm != null && cb != null) {
                cm.unregisterNetworkCallback(cb)
            }
        }
        networkCallback = null
        connectivityManager = null
    }

    private fun nudgeReconnect() {
        reconnectRequested.set(true)
        ServerClient.resetCache()
        runCatching { activeConn?.disconnect() }
        sleepLock.withLock { sleepCond.signalAll() }
    }

    private fun waitBackoff(ms: Long) {
        sleepLock.withLock {
            if (!running.get() || reconnectRequested.get()) return
            try {
                sleepCond.await(ms, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
            }
        }
    }

    private fun startAsForeground(statusText: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_SYNC,
                "Live Server CDC Sync",
                NotificationManager.IMPORTANCE_MIN,
            ).apply {
                description = "Keeps Daikoku connected for real-time server CDC push updates"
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
        var backoffMs = 1_500L
        var firstAttempt = true

        while (running.get()) {
            if (reconnectRequested.compareAndSet(true, false)) {
                backoffMs = 1_500L
            }
            val s = db.getSettings()
            if (!s.cdcEnabled || s.cdcServerUrl.isBlank()) {
                stopSelf()
                return
            }

            try {
                if (firstAttempt || _status.value != "Live") {
                    setSyncState("Connecting", "Connecting to Daikoku server...")
                    firstAttempt = false
                }
                val (connectedBase, conn) = ServerClient.openSseConnection(
                    settings = s,
                    sinceSeq = s.cdcLastSeq,
                    connectTimeoutMs = 7_000,
                    readTimeoutMs = 25_000, // server sends keepalive every 10s
                )
                activeConn = conn

                val code = conn.responseCode
                if (code == 401 || code == 403) {
                    conn.disconnect()
                    setSyncState("Auth Error", "Invalid or missing Server Webhook Token (HTTP $code)")
                    waitBackoff(12_000L)
                    continue
                }
                if (code != 200) {
                    conn.disconnect()
                    setSyncState("Offline", "Server returned HTTP $code — retrying")
                    waitBackoff(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(15_000L)
                    continue
                }

                backoffMs = 1_500L
                val shortHost = connectedBase.removePrefix("http://").removePrefix("https://")
                setSyncState("Live", "Connected ($shortHost)")
                reconcileChatFromServer(db, s)

                BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                    var currentEvent = ""
                    val dataBuf = StringBuilder()
                    while (running.get() && !reconnectRequested.get()) {
                        val line = reader.readLine() ?: break
                        when {
                            line.startsWith(":") -> { /* 10s keepalive */ }
                            line.startsWith("event:") -> currentEvent = line.removePrefix("event:").trim()
                            line.startsWith("data:") -> dataBuf.append(line.removePrefix("data:").trim())
                            line.isBlank() -> {
                                if (dataBuf.isNotEmpty()) {
                                    when (currentEvent) {
                                        "cdc" -> applyCdcEvent(db, dataBuf.toString(), s)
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
                // Clean EOF or requested reconnect: retry quickly
                if (running.get() && !reconnectRequested.get()) {
                    setSyncState("Connecting", "Reconnecting to Daikoku server...")
                    waitBackoff(1_500L)
                }
            } catch (_: InterruptedException) {
                break
            } catch (e: Exception) {
                _remoteAgentTyping.value = false
                if (!running.get()) break
                if (reconnectRequested.get()) {
                    backoffMs = 1_500L
                    continue
                }
                setSyncState("Offline", "Server unreachable (${e.javaClass.simpleName}) — retrying")
                waitBackoff(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(15_000L)
            } finally {
                runCatching { activeConn?.disconnect() }
                activeConn = null
            }
        }
    }

    private fun applyCdcEvent(db: BudgetPilotDbHelper, rawJson: String, settings: com.budgetpilot.app.data.AppSettings) {
        val ev = runCatching { JSONObject(rawJson) }.getOrNull() ?: return
        val seq = ev.optLong("seq", 0L)
        if (seq <= 0L) return

        val dedupKey = "cdc:$seq"
        if (db.isAlertProcessed(dedupKey)) return

        val table = ev.optString("table_name")
        val op = ev.optString("op").uppercase()
        val payload = runCatching { JSONObject(ev.optString("payload_json", "{}")) }.getOrNull() ?: JSONObject()

        when (table) {
            "transactions" -> if (op == "INSERT" || op == "UPDATE") {
                val txDate = payload.optString("date", LocalDate.now().toString()).take(10)
                val rawMerchant = payload.optString("merchant", "Purchase").trim()
                val merchant = if (rawMerchant.equals("null", ignoreCase = true) || rawMerchant.isBlank()) "Chase Interest / Fee" else rawMerchant
                val amt = payload.optDouble("amount", 0.0)
                val txSrc = payload.optString("source", "server_cdc").trim()
                val txNotes = payload.optString("notes", "Synced via CDC #$seq")
                val notesL = txNotes.lowercase()
                val isNonPurchaseNoise = "balance is" in notesL ||
                    "statement balance" in notesL ||
                    "available credit" in notesL ||
                    "payment received" in notesL
                if (!isNonPurchaseNoise && amt > 0.0) {
                    val tx = db.reconcileOrInsertServerTransaction(
                        txDate = txDate,
                        merchant = merchant,
                        category = payload.optString("category", "Auto"),
                        amount = amt,
                        txType = payload.optString("tx_type", "expense"),
                        source = txSrc.ifBlank { "server_cdc" },
                        notes = txNotes,
                    )
                    if (tx != null && op == "INSERT") {
                        val snap = db.buildSnapshot()
                        LocalAlertNotifier.notifyForPurchase(applicationContext, db, tx, snap.analytics)
                    }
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
                "INSERT" -> reconcileChatFromServer(db, settings)
                "CLEAR" -> db.clearChat()
            }
            "pending_actions" -> {
                // Triggers ViewModel to refresh pending confirmation cards live
            }
            "ota_release" -> {
                val verCode = payload.optInt("version_code", 0)
                val verName = payload.optString("version_name", "")
                val notes = payload.optString("release_notes", "Tap to download & install over the air.")
                if (verCode > com.budgetpilot.app.data.OtaUpdater.installedVersionCode) {
                    LocalAlertNotifier.sendNotification(
                        context = applicationContext,
                        channelId = LocalAlertNotifier.CHANNEL_SUMMARIES,
                        title = "Daikoku Update Ready (v$verName)",
                        body = notes.ifBlank { "Open Daikoku and tap Install to update over the air." },
                        urgent = false,
                    )
                }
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

    private fun reconcileChatFromServer(db: BudgetPilotDbHelper, settings: com.budgetpilot.app.data.AppSettings) {
        runCatching {
            val res = ServerClient.request(
                settings = settings,
                pathWithQuery = "/api/chat",
                method = "GET",
                connectTimeoutMs = 5_000,
                readTimeoutMs = 8_000,
            )
            if (res.isSuccess) {
                val obj = JSONObject(res.body)
                if (obj.has("agent_typing")) {
                    _remoteAgentTyping.value = obj.optBoolean("agent_typing", false)
                }
                val arr = obj.optJSONArray("messages")
                if (arr != null) {
                    db.syncChatMessagesFromServer(arr)
                    _lastEventTick.value = System.currentTimeMillis()
                }
            }
        }
    }
}
