package com.budgetpilot.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.budgetpilot.app.ai.CoachActionEngine
import com.budgetpilot.app.ai.GeminiClient
import com.budgetpilot.app.data.AppSettings
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import com.budgetpilot.app.data.BudgetPilotDbHelper
import com.budgetpilot.app.data.ChatAttachmentDraft
import com.budgetpilot.app.data.ChatThread
import com.budgetpilot.app.data.CustomEstimateItem
import com.budgetpilot.app.data.DashboardSnapshot
import com.budgetpilot.app.data.DebtAccount
import com.budgetpilot.app.data.OtaReleaseInfo
import com.budgetpilot.app.data.OtaUpdater
import com.budgetpilot.app.data.PlaidClient
import com.budgetpilot.app.data.RentAffordabilityResult
import com.budgetpilot.app.data.SavedPayoffPlan
import com.budgetpilot.app.data.ServerClient
import com.budgetpilot.app.data.TransactionItem
import com.budgetpilot.app.data.UserProfile
import com.budgetpilot.app.data.WeeklyAnomaly
import com.budgetpilot.app.data.WeeklyCategorySpend
import com.budgetpilot.app.data.WeeklyReportSummary
import com.budgetpilot.app.engine.FinanceEngine
import com.budgetpilot.app.notifications.CardAlertParser
import com.budgetpilot.app.notifications.CdcSyncService
import com.budgetpilot.app.notifications.ImapEmailScraper
import com.budgetpilot.app.notifications.LocalAlertNotifier
import com.budgetpilot.app.notifications.ParsedCardAlert
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.LocalDate

data class PendingAgentAction(
    val id: Long,
    val action: String,
    val summary: String,
    val payloadJson: String,
    val status: String,
)

class BudgetPilotViewModel(application: Application) : AndroidViewModel(application) {

    private val db = BudgetPilotDbHelper.getInstance(application)

    private val _snapshot = MutableStateFlow<DashboardSnapshot?>(null)
    val snapshot: StateFlow<DashboardSnapshot?> = _snapshot.asStateFlow()

    private val _rentPreview = MutableStateFlow<RentAffordabilityResult?>(null)
    val rentPreview: StateFlow<RentAffordabilityResult?> = _rentPreview.asStateFlow()

    private val _models = MutableStateFlow(GeminiClient.defaultModels)
    val models: StateFlow<List<Pair<String, String>>> = _models.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _lastAssistantSpeech = MutableStateFlow<Pair<Long, String>?>(null)
    val lastAssistantSpeech: StateFlow<Pair<Long, String>?> = _lastAssistantSpeech.asStateFlow()

    private val _pendingActions = MutableStateFlow<List<PendingAgentAction>>(emptyList())
    val pendingActions: StateFlow<List<PendingAgentAction>> = _pendingActions.asStateFlow()

    private val _chatThreads = MutableStateFlow<List<ChatThread>>(emptyList())
    val chatThreads: StateFlow<List<ChatThread>> = _chatThreads.asStateFlow()

    private val _activeThreadId = MutableStateFlow(0L)
    val activeThreadId: StateFlow<Long> = _activeThreadId.asStateFlow()

    private val _weeklyReport = MutableStateFlow<WeeklyReportSummary?>(null)
    val weeklyReport: StateFlow<WeeklyReportSummary?> = _weeklyReport.asStateFlow()

    private val _weeklyReportLoading = MutableStateFlow(false)
    val weeklyReportLoading: StateFlow<Boolean> = _weeklyReportLoading.asStateFlow()

    private val _savedPayoffPlan = MutableStateFlow<SavedPayoffPlan?>(null)
    val savedPayoffPlan: StateFlow<SavedPayoffPlan?> = _savedPayoffPlan.asStateFlow()

    private val _otaRelease = MutableStateFlow<OtaReleaseInfo?>(null)
    val otaRelease: StateFlow<OtaReleaseInfo?> = _otaRelease.asStateFlow()

    private val _otaDownloadProgress = MutableStateFlow<Float?>(null)
    val otaDownloadProgress: StateFlow<Float?> = _otaDownloadProgress.asStateFlow()

    val cdcStatus: StateFlow<String> = CdcSyncService.status
    val cdcStatusDetail: StateFlow<String> = CdcSyncService.statusDetail
    val remoteAgentTyping: StateFlow<Boolean> = CdcSyncService.remoteAgentTyping

    init {
        loadLocalPayoffPlan()
        refresh()
        syncChatFromServerQuietly()
        fetchWeeklyReportQuietly()
        fetchPayoffPlanQuietly()
        checkForOtaUpdate(userInitiated = false)
        viewModelScope.launch {
            CdcSyncService.lastEventTick.collect { seq ->
                if (seq > 0L) {
                    refresh()
                    syncChatFromServerQuietly()
                    fetchWeeklyReportQuietly()
                    fetchPayoffPlanQuietly()
                    checkForOtaUpdate(userInitiated = false)
                }
            }
        }
    }

    fun checkForOtaUpdate(userInitiated: Boolean = true) {
        viewModelScope.launch(Dispatchers.IO) {
            val s = db.getSettings()
            if (s.cdcServerUrl.isBlank()) {
                if (userInitiated) _message.value = "Server URL not configured."
                return@launch
            }
            try {
                val info = OtaUpdater.checkLatest(s)
                if (info != null) {
                    _otaRelease.value = info
                    if (userInitiated) {
                        _message.value = when {
                            info.isUpdateAvailable -> "Update v${info.versionName} (build ${info.versionCode}) is ready!"
                            info.available -> "You're up to date (v${OtaUpdater.installedVersionName}, build ${OtaUpdater.installedVersionCode})."
                            else -> "No OTA release published on server yet."
                        }
                    }
                } else if (userInitiated) {
                    _message.value = "Could not check for updates — verify server connection."
                }
            } catch (e: Exception) {
                if (userInitiated) _message.value = "Update check failed: ${e.message}"
            }
        }
    }

    fun downloadAndInstallOtaUpdate() {
        if (_otaDownloadProgress.value != null) return
        val app = getApplication<Application>()
        if (OtaUpdater.needsInstallPermission(app)) {
            _message.value = "Enable 'Allow from this source' for Daikoku, then tap Install again."
            OtaUpdater.openInstallPermissionSettings(app)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val s = db.getSettings()
            try {
                _otaDownloadProgress.value = 0.01f
                val info = _otaRelease.value?.takeIf { it.available } ?: OtaUpdater.checkLatest(s)
                if (info == null || !info.available) {
                    _message.value = "No OTA APK available on server."
                    return@launch
                }
                _otaRelease.value = info
                val apkFile = OtaUpdater.downloadAndVerify(app, s, info) { p ->
                    _otaDownloadProgress.value = p
                }
                viewModelScope.launch(Dispatchers.Main) {
                    OtaUpdater.launchApkInstaller(app, apkFile)
                }
            } catch (e: Exception) {
                _message.value = "OTA download failed: ${e.message}"
            } finally {
                _otaDownloadProgress.value = null
            }
        }
    }

    private fun parsePayoffPlan(obj: JSONObject?): SavedPayoffPlan? {
        if (obj == null) return null
        val customList = mutableListOf<CustomEstimateItem>()
        val cArr = obj.optJSONArray("custom_items")
        if (cArr != null) {
            for (i in 0 until cArr.length()) {
                val c = cArr.optJSONObject(i) ?: continue
                val n = c.optString("name", "").trim()
                val a = c.optDouble("amount", 0.0)
                if (n.isNotBlank() && a > 0.0) customList += CustomEstimateItem(n, a)
            }
        }
        val defaultGross = _snapshot.value?.profile?.grossAnnual?.takeIf { it > 0.0 } ?: 135000.0
        val defaultRent = _snapshot.value?.profile?.candidateRent ?: 2200.0
        val defaultUtil = _snapshot.value?.profile?.utilitiesMonthly ?: 175.0
        return SavedPayoffPlan(
            strategy = if (obj.optString("strategy", "avalanche").lowercase() == "snowball") "snowball" else "avalanche",
            grossAnnual = obj.optDouble("gross_annual", defaultGross).takeIf { !it.isNaN() && it > 0.0 } ?: defaultGross,
            extraMonthly = obj.optDouble("extra_monthly", 0.0).takeIf { !it.isNaN() } ?: 0.0,
            monthlyDebtBudget = obj.optDouble("monthly_debt_budget", 0.0).takeIf { !it.isNaN() } ?: 0.0,
            estRent = obj.optDouble("est_rent", defaultRent).takeIf { !it.isNaN() } ?: defaultRent,
            estUtilities = obj.optDouble("est_utilities", defaultUtil).takeIf { !it.isNaN() } ?: defaultUtil,
            estFood = obj.optDouble("est_food", 650.0).takeIf { !it.isNaN() } ?: 650.0,
            estOtherLiving = obj.optDouble("est_other_living", 600.0).takeIf { !it.isNaN() } ?: 600.0,
            estSavings = obj.optDouble("est_savings", 400.0).takeIf { !it.isNaN() } ?: 400.0,
            estInvest = obj.optDouble("est_invest", 300.0).takeIf { !it.isNaN() } ?: 300.0,
            equityShares = obj.optDouble("equity_shares", 0.0).takeIf { !it.isNaN() && it >= 0.0 } ?: 0.0,
            equitySharePrice = obj.optDouble("equity_share_price", 0.0).takeIf { !it.isNaN() && it >= 0.0 } ?: 0.0,
            lumpSum = obj.optDouble("lump_sum", 0.0).takeIf { !it.isNaN() } ?: 0.0,
            years = obj.optInt("years", 5).coerceIn(3, 10),
            expectedReturnPct = obj.optDouble("expected_return_pct", 8.0).takeIf { !it.isNaN() } ?: 8.0,
            inflationPct = obj.optDouble("inflation_pct", 3.0).takeIf { !it.isNaN() } ?: 3.0,
            realDollars = obj.optBoolean("real_dollars", true),
            customItems = customList,
            debtFreeDate = obj.optString("debt_free_date", ""),
            cardsPaidDate = obj.optString("cards_paid_date", ""),
            savedAt = obj.optString("saved_at", ""),
        )
    }

    private fun loadLocalPayoffPlan() {
        viewModelScope.launch(Dispatchers.IO) {
            val raw = db.getSavedPayoffPlanJson().trim()
            if (raw.isNotBlank()) {
                runCatching { parsePayoffPlan(JSONObject(raw)) }.getOrNull()?.let {
                    _savedPayoffPlan.value = it
                }
            }
        }
    }

    private fun fetchPayoffPlanQuietly() {
        viewModelScope.launch(Dispatchers.IO) {
            val s = db.getSettings()
            if (s.cdcServerUrl.isBlank()) return@launch
            runCatching {
                val res = ServerClient.request(
                    settings = s,
                    pathWithQuery = "/api/payoff-plan",
                    method = "GET",
                    connectTimeoutMs = 5_000,
                    readTimeoutMs = 8_000,
                )
                if (res.isSuccess) {
                    val obj = JSONObject(res.body)
                    val planObj = obj.optJSONObject("payoff_plan")
                    if (planObj != null) {
                        db.savePayoffPlanJson(planObj.toString())
                        parsePayoffPlan(planObj)?.let { _savedPayoffPlan.value = it }
                    }
                }
            }
        }
    }

    private fun parseWeeklyReport(obj: JSONObject?): WeeklyReportSummary? {
        if (obj == null) return null
        val ws = obj.optString("week_start", "")
        if (ws.isBlank()) return null
        val anomalies = mutableListOf<WeeklyAnomaly>()
        val aArr = obj.optJSONArray("anomalies")
        if (aArr != null) {
            for (i in 0 until aArr.length()) {
                val a = aArr.optJSONObject(i) ?: continue
                anomalies += WeeklyAnomaly(
                    type = a.optString("type", ""),
                    severity = a.optString("severity", "watch"),
                    category = a.optString("category", ""),
                    title = a.optString("title", ""),
                    detail = a.optString("detail", ""),
                    monthlyImpact = a.optDouble("monthly_impact", 0.0),
                )
            }
        }
        val categories = mutableListOf<WeeklyCategorySpend>()
        val cArr = obj.optJSONArray("categories")
        if (cArr != null) {
            for (i in 0 until cArr.length()) {
                val c = cArr.optJSONObject(i) ?: continue
                categories += WeeklyCategorySpend(
                    category = c.optString("category", ""),
                    thisWeek = c.optDouble("this_week", 0.0),
                    baselineWeeklyAvg = c.optDouble("baseline_weekly_avg", 0.0),
                    txCount = c.optInt("tx_count", 0),
                    status = c.optString("status", "normal"),
                )
            }
        }
        return WeeklyReportSummary(
            weekStart = ws,
            weekEnd = obj.optString("week_end", ""),
            totalSpent = obj.optDouble("total_spent", 0.0),
            baselineWeeklyAvg = obj.optDouble("baseline_weekly_avg", 0.0),
            monthlyDriftDollars = obj.optDouble("monthly_drift_dollars", 0.0),
            debtFreeDelayMonths = obj.optInt("debt_free_delay_months", 0),
            extraInterestCost = obj.optDouble("extra_interest_cost", 0.0),
            status = obj.optString("status", "on_track"),
            summaryText = obj.optString("summary_text", ""),
            anomalies = anomalies,
            categories = categories,
        )
    }

    private fun fetchWeeklyReportQuietly() {
        viewModelScope.launch(Dispatchers.IO) {
            val s = db.getSettings()
            if (s.cdcServerUrl.isBlank()) return@launch
            runCatching {
                val res = ServerClient.request(
                    settings = s,
                    pathWithQuery = "/api/reports/weekly",
                    method = "GET",
                    connectTimeoutMs = 5_000,
                    readTimeoutMs = 8_000,
                )
                if (res.isSuccess) {
                    val obj = JSONObject(res.body)
                    parseWeeklyReport(obj.optJSONObject("latest"))?.let { _weeklyReport.value = it }
                }
            }
        }
    }

    fun generateWeeklyReportNow() {
        if (_weeklyReportLoading.value) return
        viewModelScope.launch(Dispatchers.IO) {
            _weeklyReportLoading.value = true
            try {
                val s = db.getSettings()
                if (s.cdcServerUrl.isBlank()) {
                    _message.value = "Server URL not configured."
                    return@launch
                }
                val res = ServerClient.request(
                    settings = s,
                    pathWithQuery = "/api/reports/weekly/generate",
                    method = "POST",
                    jsonBody = "{}",
                    connectTimeoutMs = 6_000,
                    readTimeoutMs = 30_000,
                    retryOnReadTimeout = false,
                )
                if (res.isSuccess) {
                    val obj = JSONObject(res.body)
                    parseWeeklyReport(obj.optJSONObject("report"))?.let { _weeklyReport.value = it }
                    _message.value = "Weekly spending & habit report updated!"
                } else {
                    _message.value = "Could not refresh weekly report (HTTP ${res.code})"
                }
            } catch (e: Exception) {
                _message.value = "Weekly report error: ${e.message}"
            } finally {
                _weeklyReportLoading.value = false
            }
        }
    }

    private fun parsePendingActions(arr: JSONArray?): List<PendingAgentAction> {
        if (arr == null) return emptyList()
        val out = mutableListOf<PendingAgentAction>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optLong("id", 0L)
            if (id <= 0L) continue
            out += PendingAgentAction(
                id = id,
                action = o.optString("action", ""),
                summary = o.optString("summary", ""),
                payloadJson = o.optString("payload_json", "{}"),
                status = o.optString("status", "pending"),
            )
        }
        return out
    }

    private fun parseChatThreads(arr: JSONArray?): List<ChatThread> {
        if (arr == null) return emptyList()
        val out = mutableListOf<ChatThread>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optLong("id", 0L)
            if (id <= 0L) continue
            out += ChatThread(
                id = id,
                title = o.optString("title", "New Chat").ifBlank { "New Chat" },
                messageCount = o.optInt("message_count", 0),
                updatedAt = o.optString("updated_at", ""),
            )
        }
        return out
    }

    private fun syncChatFromServerQuietly(threadIdOverride: Long? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            val s = db.getSettings()
            if (s.cdcServerUrl.isBlank()) return@launch
            val tid = threadIdOverride ?: _activeThreadId.value
            val query = if (tid > 0L) "/api/chat?thread_id=$tid" else "/api/chat"
            runCatching {
                val res = ServerClient.request(
                    settings = s,
                    pathWithQuery = query,
                    method = "GET",
                    connectTimeoutMs = 5_000,
                    readTimeoutMs = 8_000,
                )
                if (res.isSuccess) {
                    val obj = JSONObject(res.body)
                    if (obj.has("agent_typing")) {
                        CdcSyncService.setRemoteAgentTyping(obj.optBoolean("agent_typing", false))
                    }
                    val threads = parseChatThreads(obj.optJSONArray("threads"))
                    if (threads.isNotEmpty()) _chatThreads.value = threads
                    val serverTid = obj.optLong("thread_id", 0L)
                    if (serverTid > 0L) _activeThreadId.value = serverTid
                    val arr = obj.optJSONArray("messages")
                    if (arr != null) {
                        db.syncChatMessagesFromServer(arr)
                        _snapshot.value = db.buildSnapshot()
                    }
                    _pendingActions.value = parsePendingActions(obj.optJSONArray("pending_actions"))
                }
            }
        }
    }

    fun selectChatThread(threadId: Long) {
        if (threadId <= 0L || threadId == _activeThreadId.value) return
        _activeThreadId.value = threadId
        syncChatFromServerQuietly(threadId)
    }

    fun createChatThread(title: String = "New Chat") {
        viewModelScope.launch(Dispatchers.IO) {
            val s = db.getSettings()
            if (s.cdcServerUrl.isBlank()) return@launch
            runCatching {
                val res = ServerClient.request(
                    settings = s,
                    pathWithQuery = "/api/chats",
                    method = "POST",
                    jsonBody = JSONObject().put("title", title.ifBlank { "New Chat" }).toString(),
                    connectTimeoutMs = 5_000,
                    readTimeoutMs = 10_000,
                    retryOnReadTimeout = false,
                )
                if (res.isSuccess) {
                    val obj = JSONObject(res.body)
                    val threads = parseChatThreads(obj.optJSONArray("threads"))
                    if (threads.isNotEmpty()) _chatThreads.value = threads
                    val newId = obj.optLong("thread_id", 0L)
                    if (newId > 0L) _activeThreadId.value = newId
                    db.clearChat()
                    _snapshot.value = db.buildSnapshot()
                }
            }
        }
    }

    fun renameChatThread(threadId: Long, newTitle: String) {
        val clean = newTitle.trim()
        if (threadId <= 0L || clean.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            val s = db.getSettings()
            if (s.cdcServerUrl.isBlank()) return@launch
            runCatching {
                val res = ServerClient.request(
                    settings = s,
                    pathWithQuery = "/api/chats/$threadId",
                    method = "PUT",
                    jsonBody = JSONObject().put("title", clean).toString(),
                    connectTimeoutMs = 5_000,
                    readTimeoutMs = 10_000,
                    retryOnReadTimeout = false,
                )
                if (res.isSuccess) {
                    val obj = JSONObject(res.body)
                    val threads = parseChatThreads(obj.optJSONArray("threads"))
                    if (threads.isNotEmpty()) _chatThreads.value = threads
                    _message.value = "Chat renamed"
                }
            }
        }
    }

    fun deleteChatThread(threadId: Long) {
        if (threadId <= 0L) return
        viewModelScope.launch(Dispatchers.IO) {
            val s = db.getSettings()
            if (s.cdcServerUrl.isBlank()) return@launch
            runCatching {
                val res = ServerClient.request(
                    settings = s,
                    pathWithQuery = "/api/chats/$threadId",
                    method = "DELETE",
                    connectTimeoutMs = 5_000,
                    readTimeoutMs = 10_000,
                    retryOnReadTimeout = false,
                )
                if (res.isSuccess) {
                    val obj = JSONObject(res.body)
                    val threads = parseChatThreads(obj.optJSONArray("threads"))
                    _chatThreads.value = threads
                    val nextId = obj.optLong("active_thread_id", threads.firstOrNull()?.id ?: 0L)
                    _activeThreadId.value = nextId
                    val arr = obj.optJSONArray("messages")
                    if (arr != null) {
                        db.syncChatMessagesFromServer(arr)
                        _snapshot.value = db.buildSnapshot()
                    }
                    _message.value = "Chat deleted"
                }
            }
        }
    }

    fun onAppResumed() {
        refresh()
        viewModelScope.launch(Dispatchers.IO) {
            val s = db.getSettings()
            if (s.cdcServerUrl.isBlank()) return@launch
            if (ServerClient.probeHealth(s)) {
                syncChatFromServerQuietly()
                fetchWeeklyReportQuietly()
                fetchPayoffPlanQuietly()
                checkForOtaUpdate(userInitiated = false)
            }
        }
    }

    fun reconnectServer() {
        ServerClient.resetCache()
        CdcSyncService.reconnectNow(getApplication())
        pullToSyncWithServer()
    }

    fun confirmAllPendingActions(ids: List<Long>) {
        if (ids.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val s = db.getSettings()
            if (s.cdcServerUrl.isBlank()) return@launch
            _busy.value = true
            try {
                val payload = JSONObject().put("ids", JSONArray(ids)).toString()
                val res = ServerClient.request(
                    settings = s,
                    pathWithQuery = "/api/agent/actions/confirm-all",
                    method = "POST",
                    jsonBody = payload,
                    connectTimeoutMs = 6_000,
                    readTimeoutMs = 20_000,
                )
                val resp = runCatching { JSONObject(res.body) }.getOrElse { JSONObject() }
                if (resp.has("pending_actions")) {
                    _pendingActions.value = parsePendingActions(resp.optJSONArray("pending_actions"))
                }
                val confirmed = resp.optInt("confirmed_count", 0)
                if (confirmed > 0) {
                    _message.value = if (confirmed > 1) "Applied $confirmed changes!" else "Change confirmed & applied!"
                    pullToSyncWithServer()
                } else {
                    _message.value = resp.optString("error", "Could not apply changes (HTTP ${res.code})")
                }
            } catch (e: Exception) {
                _message.value = "Confirm failed: ${e.message}"
            } finally {
                _busy.value = false
            }
        }
    }

    fun cancelAllPendingActions(ids: List<Long>) {
        if (ids.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val s = db.getSettings()
            if (s.cdcServerUrl.isBlank()) return@launch
            try {
                val payload = JSONObject().put("ids", JSONArray(ids)).toString()
                val res = ServerClient.request(
                    settings = s,
                    pathWithQuery = "/api/agent/actions/cancel-all",
                    method = "POST",
                    jsonBody = payload,
                    connectTimeoutMs = 6_000,
                    readTimeoutMs = 10_000,
                )
                if (res.isSuccess) {
                    val resp = JSONObject(res.body)
                    if (resp.has("pending_actions")) {
                        _pendingActions.value = parsePendingActions(resp.optJSONArray("pending_actions"))
                    }
                    _message.value = if (ids.size > 1) "Cancelled proposed changes." else "Proposed change cancelled."
                }
            } catch (_: Exception) {}
        }
    }

    fun confirmPendingAction(actionId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            val s = db.getSettings()
            if (s.cdcServerUrl.isBlank()) return@launch
            _busy.value = true
            try {
                val res = ServerClient.request(
                    settings = s,
                    pathWithQuery = "/api/agent/actions/$actionId/confirm",
                    method = "POST",
                    jsonBody = "{}",
                    connectTimeoutMs = 6_000,
                    readTimeoutMs = 15_000,
                )
                val resp = runCatching { JSONObject(res.body) }.getOrElse { JSONObject() }
                if (resp.has("pending_actions")) {
                    _pendingActions.value = parsePendingActions(resp.optJSONArray("pending_actions"))
                }
                if (resp.optBoolean("ok", false)) {
                    _message.value = "Change confirmed & applied!"
                    pullToSyncWithServer()
                } else {
                    _message.value = resp.optString("error", "Could not apply change (HTTP ${res.code})")
                }
            } catch (e: Exception) {
                _message.value = "Confirm failed: ${e.message}"
            } finally {
                _busy.value = false
            }
        }
    }

    fun cancelPendingAction(actionId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            val s = db.getSettings()
            if (s.cdcServerUrl.isBlank()) return@launch
            try {
                val res = ServerClient.request(
                    settings = s,
                    pathWithQuery = "/api/agent/actions/$actionId/cancel",
                    method = "POST",
                    jsonBody = "{}",
                    connectTimeoutMs = 6_000,
                    readTimeoutMs = 10_000,
                )
                if (res.isSuccess) {
                    val resp = JSONObject(res.body)
                    if (resp.has("pending_actions")) {
                        _pendingActions.value = parsePendingActions(resp.optJSONArray("pending_actions"))
                    }
                    _message.value = "Proposed change cancelled."
                }
            } catch (_: Exception) {}
        }
    }

    fun clearMessage() {
        _message.value = null
    }

    fun refresh() {
        viewModelScope.launch(Dispatchers.IO) {
            db.pruneLightweightCache(35)
            val snap = db.buildSnapshot()
            _snapshot.value = snap
            _rentPreview.value = snap.rent
            com.budgetpilot.app.widget.DailySpendWidgetProvider.updateAll(getApplication())
        }
    }

    fun pullToSyncWithServer() {
        if (_isRefreshing.value) return
        viewModelScope.launch(Dispatchers.IO) {
            _isRefreshing.value = true
            try {
                val s = db.getSettings()
                val baseUrl = s.cdcServerUrl.trim().trimEnd('/')
                val token = s.cdcToken.trim()

                if (baseUrl.isNotBlank()) {
                    val profile = db.getProfile()
                    val budgets = db.listBudgets()
                    val debts = db.listDebts()
                    val txs = db.listTransactions(500)

                    val payload = JSONObject().apply {
                        put("sync_plaid", true)
                        put(
                            "profile",
                            JSONObject().apply {
                                put("pay_type", profile.payType)
                                put("gross_annual", profile.grossAnnual)
                                put("hourly_rate", profile.hourlyRate)
                                put("hours_per_week", profile.hoursPerWeek)
                                put("pay_frequency", profile.payFrequency)
                                put("filing_status", profile.filingStatus)
                                put("state", profile.state)
                                put("local_tax_pct", profile.localTaxPct)
                                put("retirement_401k_pct", profile.retirement401kPct)
                                put("health_insurance_per_paycheck", profile.healthPerPaycheck)
                                put("hsa_per_paycheck", profile.hsaPerPaycheck)
                                put("posttax_per_paycheck", profile.posttaxPerPaycheck)
                                put("target_city", profile.targetCity)
                                put("candidate_rent", profile.candidateRent)
                                put("utilities_monthly", profile.utilitiesMonthly)
                                put("non_rent_essentials", profile.nonRentEssentials)
                                put("extra_debt_payment", profile.extraDebtPayment)
                                put("debt_strategy", profile.debtStrategy)
                            },
                        )
                        put(
                            "budgets",
                            JSONArray().apply {
                                budgets.forEach { b ->
                                    put(
                                        JSONObject().apply {
                                            put("category", b.category)
                                            put("monthly_limit", b.monthlyLimit)
                                            put("kind", b.kind)
                                        }
                                    )
                                }
                            },
                        )
                        put(
                            "debts",
                            JSONArray().apply {
                                debts.forEach { d ->
                                    put(
                                        JSONObject().apply {
                                            put("name", d.name)
                                            put("category", d.category)
                                            put("balance", d.balance)
                                            put("apr", d.apr)
                                            put("min_payment", d.minPayment)
                                            put("due_day", d.dueDay)
                                        }
                                    )
                                }
                            },
                        )
                        put(
                            "transactions",
                            JSONArray().apply {
                                txs.forEach { t ->
                                    put(
                                        JSONObject().apply {
                                            put("date", t.date)
                                            put("merchant", t.merchant)
                                            put("category", t.category)
                                            put("amount", t.amount)
                                            put("tx_type", t.txType)
                                            put("source", t.source)
                                            put("notes", t.notes)
                                        }
                                    )
                                }
                            },
                        )
                        val plaidItems = db.listPlaidItems()
                        if (plaidItems.isNotEmpty()) {
                            put(
                                "plaid_items",
                                JSONArray().apply {
                                    plaidItems.forEach { item ->
                                        put(
                                            JSONObject().apply {
                                                put("institution_name", item.institutionName)
                                                put("item_type", item.itemType)
                                                put("access_token", item.accessToken)
                                                put("cursor", item.cursor)
                                            }
                                        )
                                    }
                                },
                            )
                        }
                        val investments = db.listInvestments()
                        if (investments.isNotEmpty()) {
                            put(
                                "investments",
                                JSONArray().apply {
                                    investments.forEach { inv ->
                                        put(
                                            JSONObject().apply {
                                                put("account_name", inv.accountName)
                                                put("institution_name", inv.institutionName)
                                                put("account_type", inv.accountType)
                                                put("balance", inv.balance)
                                                put("cost_basis", inv.costBasis)
                                                put("holdings_count", inv.holdingsCount)
                                            }
                                        )
                                    }
                                },
                            )
                        }
                        val chatMsgs = db.listChatMessages(80)
                        if (chatMsgs.isNotEmpty()) {
                            put(
                                "chat_messages",
                                JSONArray().apply {
                                    chatMsgs.forEach { m ->
                                        put(
                                            JSONObject().apply {
                                                put("role", m.role)
                                                put("content", m.content)
                                                put("model", m.model)
                                                put("created_at", m.createdAt)
                                            }
                                        )
                                    }
                                },
                            )
                        }
                        if (s.plaidAccessToken.isNotBlank() || plaidItems.isNotEmpty()) {
                            put(
                                "plaid",
                                JSONObject().apply {
                                    put("plaid_env", s.plaidEnv)
                                    put("plaid_client_id", s.plaidClientId)
                                    put("plaid_secret", s.plaidSecret)
                                    put("plaid_access_token", s.plaidAccessToken)
                                    put("plaid_institution_name", s.plaidInstitutionName)
                                    put("plaid_cursor", s.plaidCursor)
                                },
                            )
                        }
                    }

                    try {
                        val res = ServerClient.request(
                            settings = s,
                            pathWithQuery = "/api/sync/full",
                            method = "POST",
                            jsonBody = payload.toString(),
                            connectTimeoutMs = 6_000,
                            readTimeoutMs = 40_000,
                        )
                        val code = res.code
                        val bodyText = res.body

                        if (code == 200) {
                            val resp = JSONObject(bodyText)
                            val addedLocal = db.applyServerFullSync(
                                profileJson = resp.optJSONObject("profile"),
                                budgetsArr = resp.optJSONArray("budgets"),
                                debtsArr = resp.optJSONArray("debts"),
                                txArr = resp.optJSONArray("transactions"),
                                latestCdcSeq = resp.optLong("latest_cdc_seq", 0L),
                                investmentsArr = resp.optJSONArray("investments"),
                                chatArr = resp.optJSONArray("chat_messages"),
                            )
                            val planObj = resp.optJSONObject("payoff_plan")
                            if (planObj != null) {
                                db.savePayoffPlanJson(planObj.toString())
                                parsePayoffPlan(planObj)?.let { _savedPayoffPlan.value = it }
                            }
                            val weeklyArr = resp.optJSONArray("weekly_reports")
                            if (weeklyArr != null && weeklyArr.length() > 0) {
                                parseWeeklyReport(weeklyArr.optJSONObject(0))?.let { _weeklyReport.value = it }
                            }
                            val summary = resp.optJSONObject("summary")
                            val backedUp = summary?.optInt("backed_up_tx", 0) ?: 0
                            val plaidNew = summary?.optInt("plaid_added", 0) ?: 0
                            val snap = db.buildSnapshot()
                            _snapshot.value = snap
                            _rentPreview.value = snap.rent
                            com.budgetpilot.app.widget.DailySpendWidgetProvider.updateAll(getApplication())
                            CdcSyncService.ensureRunning(getApplication())

                            val parts = mutableListOf<String>()
                            if (backedUp > 0) parts += "backed up $backedUp"
                            if (plaidNew > 0 || addedLocal > 0) parts += "+${maxOf(plaidNew, addedLocal)} new"
                            _message.value = if (parts.isEmpty()) {
                                "Synced & backed up with server"
                            } else {
                                "Server synced (${parts.joinToString(", ")})"
                            }
                            return@launch
                        } else if (code == 401) {
                            val snap = db.buildSnapshot()
                            _snapshot.value = snap
                            _rentPreview.value = snap.rent
                            _message.value = "Server auth error — paste Webhook Token in Settings"
                            return@launch
                        }
                    } catch (_: Exception) {
                        // Fall through to local refresh below
                    }
                }

                // Fallback: refresh local Plaid (if linked) + rebuild snapshot
                if (s.plaidAccessToken.isNotBlank() && s.plaidClientId.isNotBlank() && s.plaidSecret.isNotBlank()) {
                    val res = PlaidClient.syncBankData(db, s)
                    if (res.newCursor.isNotBlank() && res.newCursor != s.plaidCursor) {
                        db.saveSettings(s.copy(plaidCursor = res.newCursor))
                    }
                }
                db.pruneLightweightCache(35)
                val snap = db.buildSnapshot()
                _snapshot.value = snap
                _rentPreview.value = snap.rent
                com.budgetpilot.app.widget.DailySpendWidgetProvider.updateAll(getApplication())
                _message.value = if (baseUrl.isNotBlank()) {
                    "Server unreachable — refreshed local data"
                } else {
                    "Refreshed local data"
                }
            } finally {
                _isRefreshing.value = false
            }
        }
    }

    fun logPurchase(merchant: String, amount: Double, category: String = "Auto") {
        if (merchant.isBlank() || amount <= 0.0) return
        viewModelScope.launch(Dispatchers.IO) {
            val tx = db.addTransaction(
                TransactionItem(
                    date = LocalDate.now().toString(),
                    merchant = merchant.trim(),
                    category = category,
                    amount = amount,
                    source = "manual",
                )
            )
            val snap = db.buildSnapshot()
            LocalAlertNotifier.notifyForPurchase(getApplication(), db, tx, snap.analytics)
            val updated = db.buildSnapshot()
            _snapshot.value = updated
            _rentPreview.value = updated.rent
            com.budgetpilot.app.widget.DailySpendWidgetProvider.updateAll(getApplication())
            _message.value = "Logged $${"%.2f".format(tx.amount)} (${tx.category}) & updated regression!"
        }
    }

    fun deleteTransaction(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            db.deleteTransaction(id)
            refresh()
            _message.value = "Transaction removed."
        }
    }

    fun updateTransaction(id: Long, merchant: String, category: String) {
        viewModelScope.launch(Dispatchers.IO) {
            db.updateTransaction(id, merchant, category)
            refresh()
            _message.value = "Transaction updated."
        }
    }

    fun saveProfile(profile: UserProfile) {
        viewModelScope.launch(Dispatchers.IO) {
            db.saveProfile(profile.copy(isDemoData = false))
            val snap = db.buildSnapshot()
            _snapshot.value = snap
            _rentPreview.value = snap.rent
            _message.value = "Paycheck & rent profile saved!"
        }
    }

    fun previewRent(candidateRent: Double, utilities: Double) {
        val snap = _snapshot.value ?: return
        val discBudget = snap.budgets.filter { it.kind == "discretionary" }.sumOf { it.monthlyLimit }.takeIf { it > 0 } ?: 450.0
        _rentPreview.value = FinanceEngine.calculateRentAffordability(
            paycheck = snap.paycheck,
            debts = snap.debts,
            candidateRent = candidateRent,
            utilitiesMonthly = utilities,
            nonRentEssentials = snap.profile.nonRentEssentials,
            discretionaryBudget = discBudget,
        )
    }

    fun saveExtraDebtPayment(extra: Double) {
        val snap = _snapshot.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            db.saveProfile(snap.profile.copy(extraDebtPayment = extra))
            refresh()
        }
    }

    fun savePayoffPlan(plan: SavedPayoffPlan) {
        val snap = _snapshot.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            db.saveProfile(
                snap.profile.copy(
                    grossAnnual = if (plan.grossAnnual > 0.0) plan.grossAnnual else snap.profile.grossAnnual,
                    extraDebtPayment = plan.extraMonthly,
                    candidateRent = plan.estRent,
                    utilitiesMonthly = plan.estUtilities,
                    debtStrategy = plan.strategy,
                )
            )
            val reqBody = JSONObject().apply {
                put("strategy", plan.strategy)
                put("use_budget_model", true)
                put("gross_annual", plan.grossAnnual)
                put("extra_monthly", plan.extraMonthly)
                put("monthly_debt_budget", plan.monthlyDebtBudget)
                put("est_rent", plan.estRent)
                put("est_utilities", plan.estUtilities)
                put("est_food", plan.estFood)
                put("est_other_living", plan.estOtherLiving)
                put("est_savings", plan.estSavings)
                put("est_invest", plan.estInvest)
                put("equity_shares", plan.equityShares)
                put("equity_share_price", plan.equitySharePrice)
                put("lump_sum", plan.lumpSum)
                put("years", plan.years)
                put("expected_return_pct", plan.expectedReturnPct)
                put("inflation_pct", plan.inflationPct)
                put("real_dollars", plan.realDollars)
                put("debt_free_date", plan.debtFreeDate)
                put("cards_paid_date", plan.cardsPaidDate)
                put("saved_at", plan.savedAt)
                put(
                    "custom_items",
                    JSONArray().apply {
                        plan.customItems.forEach { item ->
                            put(JSONObject().put("name", item.name).put("amount", item.amount))
                        }
                    },
                )
            }
            // Optimistically store locally first
            db.savePayoffPlanJson(reqBody.toString())
            _savedPayoffPlan.value = plan

            val s = db.getSettings()
            if (s.cdcServerUrl.isNotBlank()) {
                runCatching {
                    val res = ServerClient.request(
                        settings = s,
                        pathWithQuery = "/api/payoff-plan",
                        method = "POST",
                        jsonBody = reqBody.toString(),
                        connectTimeoutMs = 6_000,
                        readTimeoutMs = 15_000,
                    )
                    if (res.isSuccess) {
                        val respObj = JSONObject(res.body)
                        val serverPlan = respObj.optJSONObject("payoff_plan")
                        if (serverPlan != null) {
                            db.savePayoffPlanJson(serverPlan.toString())
                            parsePayoffPlan(serverPlan)?.let { _savedPayoffPlan.value = it }
                        }
                    }
                }
            }
            val updated = db.buildSnapshot()
            _snapshot.value = updated
            _rentPreview.value = updated.rent
            _message.value = "Payoff plan saved & synced (${plan.strategy.uppercase()} • Debt-Free ${plan.debtFreeDate})!"
        }
    }

    fun addDebt(name: String, category: String, balance: Double, apr: Double, minPayment: Double) {
        if (name.isBlank() || balance <= 0.0) return
        viewModelScope.launch(Dispatchers.IO) {
            db.addDebt(DebtAccount(0, name.trim(), category, balance, apr, minPayment))
            refresh()
            _message.value = "Added $name to Debt Avalanche plan."
        }
    }

    fun deleteDebt(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            db.deleteDebt(id)
            refresh()
            _message.value = "Debt removed."
        }
    }

    fun updateBudgetCap(category: String, newLimit: Double, kind: String) {
        viewModelScope.launch(Dispatchers.IO) {
            db.upsertBudget(category, newLimit, kind)
            refresh()
            _message.value = "Updated $category budget to $${newLimit.toInt()}/mo."
        }
    }

    fun addGoal(name: String, targetAmount: Double, savedAmount: Double, targetDate: String) {
        if (name.isBlank() || targetAmount <= 0.0) return
        viewModelScope.launch(Dispatchers.IO) {
            db.addGoal(name, targetAmount, savedAmount, targetDate)
            refresh()
            _message.value = "Goal '$name' added — daily spending limit updated!"
        }
    }

    fun contributeToGoal(id: Long, currentSaved: Double, delta: Double) {
        viewModelScope.launch(Dispatchers.IO) {
            db.updateGoalSaved(id, currentSaved + delta)
            refresh()
            _message.value = "Updated goal progress!"
        }
    }

    fun deleteGoal(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            db.deleteGoal(id)
            refresh()
            _message.value = "Goal removed."
        }
    }

    fun executeWidgetAction(actionJson: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching {
                CoachActionEngine.executeAction(db, JSONObject(actionJson))
            }.getOrNull()
            refresh()
            _message.value = result ?: "Action could not be applied."
        }
    }

    fun sendChat(
        prompt: String,
        autoSpeak: Boolean,
        attachments: List<ChatAttachmentDraft> = emptyList(),
    ) {
        val cleanInput = prompt.trim()
        if ((cleanInput.isBlank() && attachments.isEmpty()) || _busy.value) return
        val clean = cleanInput.ifBlank {
            "Please analyze the attached file(s): ${attachments.take(3).joinToString(", ") { it.name }}"
        }
        val clientMsgId = java.util.UUID.randomUUID().toString()
        viewModelScope.launch(Dispatchers.IO) {
            _busy.value = true
            try {
                val history = db.listChatMessages(20)
                val optimisticArt = if (attachments.isNotEmpty()) {
                    JSONObject().put(
                        "attachments",
                        JSONArray().apply {
                            attachments.forEach { a ->
                                put(
                                    JSONObject()
                                        .put("name", a.name)
                                        .put("mime_type", a.mimeType)
                                        .put("size", a.sizeBytes),
                                )
                            }
                        },
                    ).toString()
                } else {
                    ""
                }
                db.addChatMessage("user", clean, artifactsJson = optimisticArt)
                _snapshot.value = db.buildSnapshot()

                val settings = db.getSettings()
                val baseUrl = settings.cdcServerUrl.trim().trimEnd('/')

                // 1. Route through Mac Server's full tool-calling Gemini Agent (SQL + Python + Forecast + Files + Sync!)
                var handledByServer = false
                var serverErrorMsg = ""
                if (baseUrl.isNotBlank()) {
                    try {
                        val reqObj = JSONObject()
                            .put("message", clean)
                            .put("client_msg_id", clientMsgId)
                        if (_activeThreadId.value > 0L) {
                            reqObj.put("thread_id", _activeThreadId.value)
                        }
                        if (attachments.isNotEmpty()) {
                            reqObj.put(
                                "attachments",
                                JSONArray().apply {
                                    attachments.forEach { a ->
                                        put(
                                            JSONObject()
                                                .put("name", a.name)
                                                .put("mime_type", a.mimeType)
                                                .put("data_base64", a.dataBase64),
                                        )
                                    }
                                },
                            )
                        }
                        val reqJson = reqObj.toString()
                        val res = ServerClient.request(
                            settings = settings,
                            pathWithQuery = "/api/chat",
                            method = "POST",
                            jsonBody = reqJson,
                            connectTimeoutMs = 8_000,
                            readTimeoutMs = 120_000,
                            retryOnReadTimeout = false,
                        )
                        if (res.isSuccess) {
                            val resp = JSONObject(res.body)
                            val replyObj = resp.optJSONObject("reply")
                            val replyText = replyObj?.optString("content").orEmpty().trim()
                            val modelUsed = replyObj?.optString("model").orEmpty().ifBlank { "server-agent" }
                            if (resp.has("pending_actions")) {
                                _pendingActions.value = parsePendingActions(resp.optJSONArray("pending_actions"))
                            }
                            val threads = parseChatThreads(resp.optJSONArray("threads"))
                            if (threads.isNotEmpty()) _chatThreads.value = threads
                            val respTid = resp.optLong("thread_id", 0L)
                            if (respTid > 0L) _activeThreadId.value = respTid
                            val serverMsgs = resp.optJSONArray("messages")
                            if (serverMsgs != null) {
                                db.syncChatMessagesFromServer(serverMsgs)
                            } else if (replyText.isNotBlank()) {
                                db.addChatMessage(
                                    role = "assistant",
                                    content = replyText,
                                    model = modelUsed,
                                )
                            }
                            if (replyText.isNotBlank() || serverMsgs != null) {
                                val updated = db.buildSnapshot()
                                _snapshot.value = updated
                                _rentPreview.value = updated.rent
                                if (autoSpeak && replyText.isNotBlank()) {
                                    _lastAssistantSpeech.value = System.currentTimeMillis() to replyText
                                }
                                handledByServer = true
                            }
                        } else {
                            serverErrorMsg = "Server returned HTTP ${res.code}"
                        }
                    } catch (e: Exception) {
                        serverErrorMsg = e.message ?: e.javaClass.simpleName
                    }
                }

                if (!handledByServer && baseUrl.isNotBlank()) {
                    // NEVER fabricate unrelated offline boilerplate ("Safe today: $0/day") when server is temporarily unreachable!
                    CdcSyncService.reconnectNow(getApplication())
                    val errReply = "Couldn't reach your Daikoku Mac server ($serverErrorMsg). Make sure Tailscale is connected or tap Reconnect above, then send your message again."
                    db.addChatMessage(role = "assistant", content = errReply, model = "error")
                    _snapshot.value = db.buildSnapshot()
                    _message.value = "Server unreachable — reconnecting…"
                } else if (!handledByServer) {
                    val snap = db.buildSnapshot()
                    val (rawReply, modelUsed) = GeminiClient.chat(clean, history, snap, settings)
                    val parsed = CoachActionEngine.parseModelResponse(rawReply)
                    val applied = CoachActionEngine.executeRawActions(db, parsed.rawActions)
                    val finalProse = parsed.cleanText.ifBlank {
                        if (applied.isNotEmpty()) "Done! ${applied.joinToString(" • ")}" else rawReply
                    }
                    db.addChatMessage(
                        role = "assistant",
                        content = finalProse,
                        model = modelUsed,
                        widgetJson = parsed.widgetJson,
                        actionsApplied = applied.joinToString(" • "),
                    )
                    val updated = db.buildSnapshot()
                    _snapshot.value = updated
                    _rentPreview.value = updated.rent
                    if (applied.isNotEmpty()) {
                        _message.value = "Applied: ${applied.joinToString(" • ")}"
                    }
                    if (autoSpeak) {
                        _lastAssistantSpeech.value = System.currentTimeMillis() to finalProse
                    }
                }
            } finally {
                _busy.value = false
            }
        }
    }

    fun clearChat() {
        viewModelScope.launch(Dispatchers.IO) {
            db.clearChat()
            val s = db.getSettings()
            if (s.cdcServerUrl.isNotBlank()) {
                runCatching {
                    ServerClient.request(
                        settings = s,
                        pathWithQuery = "/api/chat",
                        method = "DELETE",
                        connectTimeoutMs = 5_000,
                        readTimeoutMs = 8_000,
                    )
                }
            }
            refresh()
        }
    }

    fun generateDailySummary(pushNotification: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            _busy.value = true
            try {
                val snap = db.buildSnapshot()
                val settings = db.getSettings()
                val (content, modelUsed) = GeminiClient.generateDailySummary(snap, settings)
                val today = LocalDate.now().toString()
                db.addDailySummary(today, content, modelUsed)
                if (pushNotification) {
                    LocalAlertNotifier.sendNotification(
                        getApplication(),
                        LocalAlertNotifier.CHANNEL_SUMMARIES,
                        "Daikoku Daily Briefing ($today)",
                        content,
                        urgent = false,
                    )
                }
                _snapshot.value = db.buildSnapshot()
                _message.value = "Daily briefing generated ($modelUsed)!"
            } finally {
                _busy.value = false
            }
        }
    }

    fun saveSettings(settings: AppSettings) {
        viewModelScope.launch(Dispatchers.IO) {
            db.saveSettings(settings)
            ServerClient.resetCache()
            if (settings.cdcEnabled && settings.cdcServerUrl.isNotBlank()) {
                CdcSyncService.reconnectNow(getApplication())
            } else {
                CdcSyncService.stop(getApplication())
            }
            refresh()
            _message.value = "Settings saved."
        }
    }

    fun fetchLiveModels(apiKey: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _busy.value = true
            try {
                val res = GeminiClient.fetchLiveModels(apiKey)
                res.onSuccess { list ->
                    if (list.isNotEmpty()) {
                        _models.value = list
                        _message.value = "Loaded ${list.size} live Gemini models!"
                    } else {
                        _message.value = "No live models returned."
                    }
                }.onFailure { err ->
                    _message.value = err.message ?: "Failed to load models."
                }
            } finally {
                _busy.value = false
            }
        }
    }

    fun simulateCardAlert(sampleTitle: String, sampleBody: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val parsed = CardAlertParser.parse(sampleTitle, sampleBody, sourceLabel = "simulated_swipe")
            if (parsed == null) {
                _message.value = "Could not detect a card purchase or balance alert in that sample text."
                return@launch
            }
            when (parsed) {
                is ParsedCardAlert.Purchase -> {
                    val tx = db.addTransaction(
                        TransactionItem(
                            date = parsed.date,
                            merchant = parsed.merchant,
                            category = parsed.category,
                            amount = parsed.amount,
                            source = "notification",
                            notes = parsed.notes,
                        )
                    )
                    val snap = db.buildSnapshot()
                    LocalAlertNotifier.notifyForPurchase(getApplication(), db, tx, snap.analytics)
                    _snapshot.value = db.buildSnapshot()
                    _message.value = "Captured $${"%.2f".format(tx.amount)} at ${tx.merchant} (${tx.category}) & fired native Android alert!"
                }
                is ParsedCardAlert.BalanceUpdate -> {
                    db.logAlert(
                        "Daily Balance Alert (No Double-Count)",
                        "Parsed balance $${"%.2f".format(parsed.balance)} (card ${parsed.cardLast4.ifBlank { "N/A" }}). Not logged as spending.",
                        "default",
                        "simulated_swipe",
                    )
                    refresh()
                    _message.value = "Detected balance alert $${"%.2f".format(parsed.balance)} — safely NOT counted as spending!"
                }
            }
        }
    }

    fun syncImapEmailsNow() {
        viewModelScope.launch(Dispatchers.IO) {
            _busy.value = true
            try {
                val res = ImapEmailScraper.syncNow(getApplication(), db)
                _snapshot.value = db.buildSnapshot()
                _message.value = res.message
            } finally {
                _busy.value = false
            }
        }
    }

    fun sendTestLocalNotification() {
        val ok = LocalAlertNotifier.sendNotification(
            getApplication(),
            LocalAlertNotifier.CHANNEL_PURCHASES,
            "Daikoku Native Alert Ready",
            "Zero ntfy or external apps needed — real-time Chase purchase & daily summaries arrive directly from your own app!",
            urgent = true,
        )
        _message.value = if (ok) "Sent native Android notification!" else "Grant Notification Permission first so Android displays alerts."
    }

    private var pendingPlaidItemType: String = "bank"

    fun startPlaidHostedLink(settings: AppSettings, itemType: String = "bank", onOpenUrl: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            _busy.value = true
            try {
                pendingPlaidItemType = itemType
                db.saveSettings(settings)
                val res = PlaidClient.createHostedLink(settings.plaidClientId, settings.plaidSecret, settings.plaidEnv, itemType)
                res.onSuccess { session ->
                    db.saveSettings(settings.copy(plaidLinkToken = session.linkToken))
                    _snapshot.value = db.buildSnapshot()
                    val label = when (itemType) {
                        "brokerage" -> "brokerage"
                        "student_loans" -> "student loans"
                        else -> "bank"
                    }
                    _message.value = "Finish linking your $label in browser, then tap Complete & Sync."
                    viewModelScope.launch(Dispatchers.Main) {
                        onOpenUrl(session.hostedLinkUrl)
                    }
                }.onFailure { err ->
                    _message.value = err.message ?: "Plaid Link creation failed."
                }
            } finally {
                _busy.value = false
            }
        }
    }

    fun completePlaidLinkAndSync(settings: AppSettings, itemType: String = pendingPlaidItemType) {
        viewModelScope.launch(Dispatchers.IO) {
            _busy.value = true
            try {
                val saved = db.getSettings().copy(
                    plaidEnv = settings.plaidEnv,
                    plaidClientId = settings.plaidClientId,
                    plaidSecret = settings.plaidSecret,
                )
                db.saveSettings(saved)
                val exRes = PlaidClient.completeHostedLink(saved.plaidClientId, saved.plaidSecret, saved.plaidEnv, saved.plaidLinkToken)
                exRes.onSuccess { ex ->
                    db.upsertPlaidItem(
                        institutionName = ex.institutionName,
                        itemType = itemType,
                        accessToken = ex.accessToken,
                    )
                    // Keep legacy settings populated with the first bank token if empty
                    val linked = if (saved.plaidAccessToken.isBlank()) {
                        saved.copy(plaidAccessToken = ex.accessToken, plaidInstitutionName = ex.institutionName)
                    } else {
                        saved
                    }
                    db.saveSettings(linked)
                    val sync = PlaidClient.syncAllItems(db, linked)
                    if (sync.newCursor.isNotBlank() && sync.newCursor != linked.plaidCursor) {
                        db.saveSettings(linked.copy(plaidCursor = sync.newCursor))
                    }
                    _snapshot.value = db.buildSnapshot()
                    _message.value = "${ex.institutionName} added! ${sync.message}"
                }.onFailure { err ->
                    _message.value = err.message ?: "Could not complete Plaid Link."
                }
            } finally {
                _busy.value = false
            }
        }
    }

    fun deletePlaidItem(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            db.deletePlaidItem(id)
            _snapshot.value = db.buildSnapshot()
            _message.value = "Institution removed."
        }
    }

    fun connectPlaidSandbox(settings: AppSettings) {
        viewModelScope.launch(Dispatchers.IO) {
            _busy.value = true
            try {
                val sbSettings = settings.copy(plaidEnv = "sandbox")
                db.saveSettings(sbSettings)
                val exRes = PlaidClient.connectSandboxInstant(sbSettings.plaidClientId, sbSettings.plaidSecret)
                exRes.onSuccess { ex ->
                    val linked = sbSettings.copy(
                        plaidAccessToken = ex.accessToken,
                        plaidInstitutionName = ex.institutionName,
                    )
                    db.saveSettings(linked)
                    val sync = PlaidClient.syncBankData(db, linked)
                    db.saveSettings(linked.copy(plaidCursor = sync.newCursor))
                    _snapshot.value = db.buildSnapshot()
                    _message.value = sync.message
                }.onFailure { err ->
                    _message.value = err.message ?: "Plaid Sandbox connection failed."
                }
            } finally {
                _busy.value = false
            }
        }
    }

    fun syncPlaidNow(settings: AppSettings) {
        viewModelScope.launch(Dispatchers.IO) {
            _busy.value = true
            try {
                val saved = db.getSettings().copy(
                    plaidEnv = settings.plaidEnv,
                    plaidClientId = settings.plaidClientId,
                    plaidSecret = settings.plaidSecret,
                )
                db.saveSettings(saved)
                val sync = PlaidClient.syncBankData(db, saved)
                if (sync.ok && sync.newCursor != saved.plaidCursor) {
                    db.saveSettings(saved.copy(plaidCursor = sync.newCursor))
                }
                _snapshot.value = db.buildSnapshot()
                _message.value = sync.message
            } finally {
                _busy.value = false
            }
        }
    }

    fun clearAllData() {
        viewModelScope.launch(Dispatchers.IO) {
            db.clearAllUserData()
            refresh()
            _message.value = "All transactions, debts & logs cleared."
        }
    }
}
