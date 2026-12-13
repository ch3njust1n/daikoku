package com.budgetpilot.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import com.budgetpilot.app.ui.screens.CoachScreen
import com.budgetpilot.app.ui.screens.ForecastScreen
import com.budgetpilot.app.ui.screens.OverviewScreen
import com.budgetpilot.app.ui.screens.SettingsScreen
import com.budgetpilot.app.ui.screens.SpendingScreen
import com.budgetpilot.app.ui.theme.AlertRed
import com.budgetpilot.app.ui.theme.BgCanvas
import com.budgetpilot.app.ui.theme.BorderHairline
import com.budgetpilot.app.ui.theme.BrandGreen
import com.budgetpilot.app.ui.theme.BrandGreenSoft
import com.budgetpilot.app.ui.theme.InkPrimary
import com.budgetpilot.app.ui.theme.InkSecondary
import com.budgetpilot.app.ui.theme.SurfaceTint
import com.budgetpilot.app.ui.theme.SurfaceWhite

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BudgetPilotApp(
    viewModel: BudgetPilotViewModel,
    notifListenerGranted: Boolean,
    postNotifGranted: Boolean,
    isVoiceListening: Boolean = false,
    voicePartialText: String = "",
    speechState: String = "idle",
    speakingText: String = "",
    onStartVoiceInput: ((String) -> Unit) -> Unit,
    onSpeak: (String) -> Unit,
    onTogglePauseSpeech: () -> Unit = {},
    onStopSpeech: () -> Unit,
    onOpenNotificationAccess: () -> Unit,
    onRequestPostNotifications: () -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    val snap by viewModel.snapshot.collectAsState()
    val models by viewModel.models.collectAsState()
    val cdcStatus by viewModel.cdcStatus.collectAsState()
    val cdcStatusDetail by viewModel.cdcStatusDetail.collectAsState()
    val isBusy by viewModel.busy.collectAsState()
    val isRefreshing by viewModel.isRefreshing.collectAsState()
    val message by viewModel.message.collectAsState()
    val speechEvent by viewModel.lastAssistantSpeech.collectAsState()
    val pendingActions by viewModel.pendingActions.collectAsState()
    val remoteAgentTyping by viewModel.remoteAgentTyping.collectAsState()
    val chatThreads by viewModel.chatThreads.collectAsState()
    val activeThreadId by viewModel.activeThreadId.collectAsState()
    val weeklyReport by viewModel.weeklyReport.collectAsState()
    val weeklyReportLoading by viewModel.weeklyReportLoading.collectAsState()
    val savedPayoffPlan by viewModel.savedPayoffPlan.collectAsState()
    val otaRelease by viewModel.otaRelease.collectAsState()
    val otaDownloadProgress by viewModel.otaDownloadProgress.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) }
    var showSettings by remember { mutableStateOf(false) }
    var dismissedOtaCode by remember { mutableIntStateOf(0) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(message) {
        if (!message.isNullOrBlank()) {
            snackbarHostState.showSnackbar(message!!)
            viewModel.clearMessage()
        }
    }

    LaunchedEffect(speechEvent) {
        speechEvent?.let { (_, txt) -> onSpeak(txt) }
    }

    val navItems = listOf(
        "Home" to Icons.Default.Dashboard,
        "Spend" to Icons.Default.Analytics,
        "Forecast" to Icons.AutoMirrored.Filled.TrendingUp,
        "Agent" to Icons.AutoMirrored.Filled.Chat,
    )

    Scaffold(
        containerColor = BgCanvas,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    val title = if (showSettings) "Settings" else when (selectedTab) {
                        0 -> "Daikoku"
                        1 -> "Spend"
                        2 -> "Forecast"
                        else -> "Agent"
                    }
                    Text(title, color = InkPrimary)
                },
                navigationIcon = {
                    if (showSettings) {
                        IconButton(onClick = { showSettings = false }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = InkPrimary)
                        }
                    }
                },
                actions = {
                    if (!showSettings) {
                        val (dotColor, pillLabel) = when (cdcStatus) {
                            "Live" -> Color(0xFF34D399) to "Live"
                            "Connecting" -> Color(0xFFFBBF24) to "Syncing"
                            "Auth Error" -> AlertRed to "Auth"
                            else -> AlertRed to "Reconnect"
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = SurfaceTint,
                            border = BorderStroke(1.dp, BorderHairline),
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .clickable { viewModel.reconnectServer() },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(Modifier.size(7.dp).clip(CircleShape).background(dotColor))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = pillLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (cdcStatus == "Live") InkSecondary else InkPrimary,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                        IconButton(onClick = { showSettings = true }) {
                            Icon(Icons.Default.Settings, contentDescription = "Settings", tint = InkSecondary)
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = BgCanvas),
            )
        },
        bottomBar = {
            if (!showSettings) {
                Column {
                    if (speechState != "idle") {
                        Surface(
                            color = SurfaceTint,
                            border = BorderStroke(1.dp, BorderHairline),
                            shape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = if (speechState == "paused") "Audio paused" else "Speaking response…",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = BrandGreen,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(onClick = onTogglePauseSpeech, modifier = Modifier.size(34.dp)) {
                                        Icon(
                                            imageVector = if (speechState == "paused") Icons.Default.PlayArrow else Icons.Default.Pause,
                                            contentDescription = if (speechState == "paused") "Resume audio" else "Pause audio",
                                            tint = InkPrimary,
                                        )
                                    }
                                    IconButton(onClick = onStopSpeech, modifier = Modifier.size(34.dp)) {
                                        Icon(
                                            imageVector = Icons.Default.Stop,
                                            contentDescription = "Stop audio",
                                            tint = InkSecondary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    NavigationBar(containerColor = SurfaceWhite, tonalElevation = 0.dp) {
                        navItems.forEachIndexed { idx, (label, icon) ->
                            NavigationBarItem(
                                selected = selectedTab == idx,
                                onClick = { selectedTab = idx },
                                icon = { Icon(icon, contentDescription = label) },
                                label = { Text(label) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = BrandGreen,
                                    selectedTextColor = BrandGreen,
                                    indicatorColor = BrandGreenSoft,
                                    unselectedIconColor = InkSecondary,
                                    unselectedTextColor = InkSecondary,
                                ),
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        val current = snap
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = { viewModel.pullToSyncWithServer() },
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            if (current == null) {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center), color = BrandGreen)
            } else if (showSettings) {
                SettingsScreen(
                    snap = current,
                    models = models,
                    cdcStatus = cdcStatus,
                    cdcStatusDetail = cdcStatusDetail,
                    isBusy = isBusy,
                    notifListenerGranted = notifListenerGranted,
                    postNotifGranted = postNotifGranted,
                    otaRelease = otaRelease,
                    otaDownloadProgress = otaDownloadProgress,
                    onCheckOtaUpdate = { viewModel.checkForOtaUpdate(userInitiated = true) },
                    onInstallOtaUpdate = { viewModel.downloadAndInstallOtaUpdate() },
                    onSaveSettings = { viewModel.saveSettings(it) },
                    onFetchLiveModels = { viewModel.fetchLiveModels(it) },
                    onStartPlaidLink = { s, itemType -> viewModel.startPlaidHostedLink(s, itemType, onOpenUrl) },
                    onCompletePlaidLink = { s, itemType -> viewModel.completePlaidLinkAndSync(s, itemType) },
                    onConnectPlaidSandbox = { s -> viewModel.connectPlaidSandbox(s) },
                    onSyncPlaidNow = { s -> viewModel.syncPlaidNow(s) },
                    onDeletePlaidItem = { id -> viewModel.deletePlaidItem(id) },
                    onOpenNotificationAccess = onOpenNotificationAccess,
                    onRequestPostNotifications = onRequestPostNotifications,
                    onSendTestLocalNotif = { viewModel.sendTestLocalNotification() },
                    onSimulateCardAlert = { t, b -> viewModel.simulateCardAlert(t, b) },
                    onSyncImapNow = { viewModel.syncImapEmailsNow() },
                    onClearChat = { viewModel.clearChat() },
                    onClearAllData = { viewModel.clearAllData() },
                )
            } else {
                Column(modifier = Modifier.fillMaxSize()) {
                    val ota = otaRelease
                    if (ota != null && ota.isUpdateAvailable && ota.versionCode != dismissedOtaCode) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = Color(0xFF10221C),
                            border = BorderStroke(1.dp, Color(0xFF34D399).copy(alpha = 0.45f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        Icons.Default.SystemUpdate,
                                        contentDescription = null,
                                        tint = Color(0xFF34D399),
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            "Update Ready • v${ota.versionName}",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = InkPrimary,
                                            maxLines = 1,
                                        )
                                        if (ota.releaseNotes.isNotBlank()) {
                                            Text(
                                                ota.releaseNotes,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = InkSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                    if (otaDownloadProgress == null) {
                                        Button(
                                            onClick = { viewModel.downloadAndInstallOtaUpdate() },
                                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                        ) {
                                            Text("Install", style = MaterialTheme.typography.labelMedium)
                                        }
                                        IconButton(
                                            onClick = { dismissedOtaCode = ota.versionCode },
                                            modifier = Modifier.size(28.dp),
                                        ) {
                                            Icon(Icons.Default.Close, contentDescription = "Dismiss", tint = InkSecondary, modifier = Modifier.size(16.dp))
                                        }
                                    } else {
                                        Text(
                                            "${(otaDownloadProgress!! * 100).toInt()}%",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = Color(0xFF34D399),
                                        )
                                    }
                                }
                                if (otaDownloadProgress != null) {
                                    LinearProgressIndicator(
                                        progress = { otaDownloadProgress!!.coerceIn(0f, 1f) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = 8.dp)
                                            .clip(RoundedCornerShape(99.dp)),
                                        color = Color(0xFF34D399),
                                        trackColor = SurfaceTint,
                                    )
                                }
                            }
                        }
                    }
                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        when (selectedTab) {
                            0 -> OverviewScreen(
                                snap = current,
                                savedPayoffPlan = savedPayoffPlan,
                                isBusy = isBusy,
                                onGenerateSummary = { viewModel.generateDailySummary(pushNotification = false) },
                                onSpeakText = onSpeak,
                                onOpenSettings = { showSettings = true },
                                onJumpToTab = { selectedTab = it },
                            )
                            1 -> SpendingScreen(
                                snap = current,
                                weeklyReport = weeklyReport,
                                weeklyReportLoading = weeklyReportLoading,
                                onRefreshWeeklyReport = { viewModel.generateWeeklyReportNow() },
                                onSaveBudgetCap = { cat, lim, kind -> viewModel.updateBudgetCap(cat, lim, kind) },
                                onUpdateTx = { id, m, c -> viewModel.updateTransaction(id, m, c) },
                                onDeleteTx = { viewModel.deleteTransaction(it) },
                            )
                            2 -> ForecastScreen(
                                snap = current,
                                savedPayoffPlan = savedPayoffPlan,
                                onSavePlan = { plan -> viewModel.savePayoffPlan(plan) },
                                onAddDebt = { n, c, b, a, m -> viewModel.addDebt(n, c, b, a, m) },
                                onDeleteDebt = { viewModel.deleteDebt(it) },
                            )
                            else -> CoachScreen(
                                messages = current.chatMessages,
                                threads = chatThreads,
                                activeThreadId = activeThreadId,
                                pendingActions = pendingActions,
                                isBusy = isBusy || remoteAgentTyping,
                                isVoiceListening = isVoiceListening,
                                voicePartialText = voicePartialText,
                                speechState = speechState,
                                speakingText = speakingText,
                                onSendChat = { msg, speak, atts -> viewModel.sendChat(msg, speak, atts) },
                                onSelectThread = { viewModel.selectChatThread(it) },
                                onCreateThread = { viewModel.createChatThread() },
                                onRenameThread = { id, title -> viewModel.renameChatThread(id, title) },
                                onDeleteThread = { viewModel.deleteChatThread(it) },
                                onExecuteWidgetAction = { actionJson -> viewModel.executeWidgetAction(actionJson) },
                                onConfirmAllActions = { ids -> viewModel.confirmAllPendingActions(ids) },
                                onCancelAllActions = { ids -> viewModel.cancelAllPendingActions(ids) },
                                onCancelAction = { id -> viewModel.cancelPendingAction(id) },
                                onStartVoiceInput = onStartVoiceInput,
                                onSpeak = onSpeak,
                            )
                        }
                    }
                }
            }
        }
    }
}
