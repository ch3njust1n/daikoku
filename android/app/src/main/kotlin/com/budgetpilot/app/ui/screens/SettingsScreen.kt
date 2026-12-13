package com.budgetpilot.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.budgetpilot.app.ai.GeminiClient
import com.budgetpilot.app.data.AppSettings
import com.budgetpilot.app.data.DashboardSnapshot
import com.budgetpilot.app.data.OtaReleaseInfo
import com.budgetpilot.app.data.OtaUpdater
import com.budgetpilot.app.ui.theme.AlertRed
import com.budgetpilot.app.ui.theme.BorderHairline
import com.budgetpilot.app.ui.theme.InkSecondary

@Composable
fun SettingsScreen(
    snap: DashboardSnapshot,
    models: List<Pair<String, String>>,
    cdcStatus: String,
    cdcStatusDetail: String,
    isBusy: Boolean,
    notifListenerGranted: Boolean,
    postNotifGranted: Boolean,
    otaRelease: OtaReleaseInfo? = null,
    otaDownloadProgress: Float? = null,
    onCheckOtaUpdate: () -> Unit = {},
    onInstallOtaUpdate: () -> Unit = {},
    onSaveSettings: (AppSettings) -> Unit,
    onFetchLiveModels: (String) -> Unit,
    onStartPlaidLink: (AppSettings, String) -> Unit,
    onCompletePlaidLink: (AppSettings, String) -> Unit,
    onConnectPlaidSandbox: (AppSettings) -> Unit,
    onSyncPlaidNow: (AppSettings) -> Unit,
    onDeletePlaidItem: (Long) -> Unit,
    onOpenNotificationAccess: () -> Unit,
    onRequestPostNotifications: () -> Unit,
    onSendTestLocalNotif: () -> Unit,
    onSimulateCardAlert: (String, String) -> Unit,
    onSyncImapNow: () -> Unit,
    onClearChat: () -> Unit,
    onClearAllData: () -> Unit,
) {
    val s = snap.settings
    var apiKey by remember(s.geminiApiKey) { mutableStateOf(s.geminiApiKey) }
    var model by remember(s.geminiModel) { mutableStateOf(s.geminiModel) }
    var thinking by remember(s.geminiThinkingLevel) { mutableStateOf(s.geminiThinkingLevel) }
    var localAlerts by remember(s.localAlertsEnabled) { mutableStateOf(s.localAlertsEnabled) }
    var alertMode by remember(s.alertMode) { mutableStateOf(s.alertMode) }

    var plaidEnv by remember(s.plaidEnv) { mutableStateOf(s.plaidEnv) }
    var plaidClientId by remember(s.plaidClientId) { mutableStateOf(s.plaidClientId) }
    var plaidSecret by remember(s.plaidSecret) { mutableStateOf(s.plaidSecret) }

    var cdcEnabled by remember(s.cdcEnabled) { mutableStateOf(s.cdcEnabled) }
    var cdcServerUrl by remember(s.cdcServerUrl) { mutableStateOf(s.cdcServerUrl) }
    var cdcToken by remember(s.cdcToken) { mutableStateOf(s.cdcToken) }

    var emailEnabled by remember(s.emailEnabled) { mutableStateOf(s.emailEnabled) }
    var imapHost by remember(s.emailImapHost) { mutableStateOf(s.emailImapHost) }
    var emailUser by remember(s.emailUsername) { mutableStateOf(s.emailUsername) }
    var emailPass by remember(s.emailPassword) { mutableStateOf(s.emailPassword) }
    var simText by remember { mutableStateOf("Chase: You made a $28.50 transaction with CHIPOTLE on your card ending in 4242") }

    fun currentSettings() = s.copy(
        geminiApiKey = apiKey,
        geminiModel = model,
        geminiThinkingLevel = thinking,
        localAlertsEnabled = localAlerts,
        alertMode = alertMode,
        plaidEnv = plaidEnv,
        plaidClientId = plaidClientId,
        plaidSecret = plaidSecret,
        cdcEnabled = cdcEnabled,
        cdcServerUrl = cdcServerUrl,
        cdcToken = cdcToken,
        emailEnabled = emailEnabled,
        emailImapHost = imapHost,
        emailUsername = emailUser,
        emailPassword = emailPass,
    )

    val validThinkingLevels = GeminiClient.thinkingLevelsForModel(model)
    if (validThinkingLevels.none { it.first == thinking }) {
        thinking = "AUTO"
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item { Spacer(Modifier.height(4.dp)) }

        // 0. Over-the-Air App Updates (via Tailscale Mac Server)
        item {
            val installedText = "Installed: v${OtaUpdater.installedVersionName} (build ${OtaUpdater.installedVersionCode})"
            val hasNew = otaRelease?.isUpdateAvailable == true
            val serverText = when {
                otaRelease == null -> "Tap Check to query your Mac server"
                !otaRelease.available -> "No OTA build published yet"
                hasNew -> "New v${otaRelease.versionName} (build ${otaRelease.versionCode}) • ${"%.1f".format(otaRelease.sizeBytes / 1048576.0)} MB"
                else -> "Up to date (latest v${otaRelease.versionName})"
            }
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Over-the-Air Updates", style = MaterialTheme.typography.titleMedium)
                    StatusPill(
                        text = if (hasNew) "Update Ready" else "v${OtaUpdater.installedVersionName}",
                        positive = true,
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(installedText, style = MaterialTheme.typography.bodySmall, color = InkSecondary)
                Text(serverText, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                val releaseNotes = otaRelease?.releaseNotes.orEmpty()
                if (releaseNotes.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(releaseNotes, style = MaterialTheme.typography.labelSmall, color = InkSecondary)
                }
                if (otaDownloadProgress != null) {
                    Spacer(Modifier.height(10.dp))
                    LinearProgressIndicator(
                        progress = { otaDownloadProgress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Downloading & verifying SHA-256… ${(otaDownloadProgress * 100).toInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = InkSecondary,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onCheckOtaUpdate,
                        enabled = otaDownloadProgress == null,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Check Now")
                    }
                    Button(
                        onClick = onInstallOtaUpdate,
                        enabled = otaDownloadProgress == null && (otaRelease?.available == true),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (hasNew && otaRelease != null) "Install v${otaRelease.versionName}" else "Reinstall")
                    }
                }
            }
        }

        // 1. Plaid Bank Sync (Multi-Institution: Banks, Student Loans, Brokerages)
        item {
            val items = snap.plaidItems
            val isLinked = items.isNotEmpty() || s.plaidAccessToken.isNotBlank()
            val subtitleText = when {
                items.isNotEmpty() -> items.joinToString(" • ") { it.institutionName }
                s.plaidAccessToken.isNotBlank() -> s.plaidInstitutionName.ifBlank { "Bank connected" }
                else -> "Connect banks, student loans & brokerages"
            }
            ExpandableSectionCard(
                title = "Plaid Institutions",
                subtitle = subtitleText,
                badgeText = if (isLinked) "${maxOf(1, items.size)} linked" else "Connect",
                isWarning = !isLinked,
                initiallyExpanded = !isLinked,
            ) {
                if (items.isNotEmpty()) {
                    items.forEach { item ->
                        val typeLabel = when (item.itemType) {
                            "brokerage" -> "Brokerage"
                            "student_loans" -> "Student Loans"
                            else -> "Bank / Cards"
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "${item.institutionName}  •  $typeLabel",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { onDeletePlaidItem(item.id) }) {
                                Text("Remove", color = AlertRed)
                            }
                        }
                    }
                    HorizontalDivider(color = BorderHairline, modifier = Modifier.padding(vertical = 6.dp))
                }

                var selectedItemType by remember { mutableStateOf("bank") }
                var showAddForm by remember { mutableStateOf(!isLinked) }
                var showCreds by remember { mutableStateOf(!isLinked) }

                if (isLinked) {
                    Button(
                        onClick = { onSyncPlaidNow(currentSettings()) },
                        enabled = !isBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Sync all institutions", maxLines = 1) }
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = { showAddForm = !showAddForm }) {
                            Text(if (showAddForm) "Hide add" else "+ Add institution")
                        }
                        TextButton(onClick = { showCreds = !showCreds }) {
                            Text(if (showCreds) "Hide keys" else "API keys")
                        }
                    }
                }

                if (showCreds) {
                    Spacer(Modifier.height(6.dp))
                    SimpleDropdown(
                        label = "Environment",
                        selectedLabel = if (plaidEnv == "sandbox") "Sandbox (Test)" else "Production (Real Banks)",
                        options = listOf("production" to "Production (Real Banks)", "sandbox" to "Sandbox (Test)"),
                        onSelected = { plaidEnv = it },
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = plaidClientId,
                        onValueChange = { plaidClientId = it },
                        label = { Text("Plaid Client ID") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = plaidSecret,
                        onValueChange = { plaidSecret = it },
                        label = { Text("Plaid Secret (${plaidEnv})") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(10.dp))
                }

                if (showAddForm) {
                    val typeLabel = when (selectedItemType) {
                        "student_loans" -> "Student Loans (Liabilities)"
                        "brokerage" -> "Brokerage / 401k (Investments)"
                        else -> "Bank / Credit Cards"
                    }
                    SimpleDropdown(
                        label = "Account Type to Add",
                        selectedLabel = typeLabel,
                        options = listOf(
                            "bank" to "Bank / Credit Cards",
                            "student_loans" to "Student Loans (Liabilities)",
                            "brokerage" to "Brokerage / 401k (Investments)",
                        ),
                        onSelected = { selectedItemType = it },
                    )
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = { onStartPlaidLink(currentSettings(), selectedItemType) },
                        enabled = !isBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("1. Connect Institution", maxLines = 1) }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { onCompletePlaidLink(currentSettings(), selectedItemType) },
                        enabled = !isBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("2. Complete & Sync", maxLines = 1) }
                }
                if (plaidEnv == "sandbox") {
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { onConnectPlaidSandbox(currentSettings()) },
                        enabled = !isBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("1-Tap Sandbox Test Sync", maxLines = 1) }
                }
            }
        }

        // 2. Always-On Server CDC Sync (Background Foreground Service)
        item {
            val isLive = cdcStatus == "Live"
            val isErr = cdcStatus == "Offline" || cdcStatus == "Auth Error"
            ExpandableSectionCard(
                title = "Live Server CDC Sync",
                subtitle = cdcStatusDetail.ifBlank { "Runs in background even when app is closed" },
                badgeText = cdcStatus,
                isWarning = isErr,
                initiallyExpanded = isErr,
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Always-on background sync", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = cdcEnabled, onCheckedChange = { cdcEnabled = it })
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = cdcServerUrl,
                    onValueChange = { cdcServerUrl = it },
                    label = { Text("Server URL (Tailscale or LAN)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = cdcToken,
                    onValueChange = { cdcToken = it },
                    label = { Text("Server Webhook Token") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                Button(onClick = { onSaveSettings(currentSettings()) }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (cdcEnabled) "Save & Connect Live Stream" else "Save")
                }
            }
        }

        // 2. Gemini AI (Current Gemini 4 / 3.8 / 3.5 Models & Per-Model Thinking Modes)
        item {
            ExpandableSectionCard(
                title = "Gemini AI",
                subtitle = "$model • $thinking",
                badgeText = if (apiKey.isNotBlank()) "Connected" else "Add key",
                isWarning = apiKey.isBlank(),
                initiallyExpanded = apiKey.isBlank(),
            ) {
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("Gemini API key") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                SimpleDropdown(
                    label = "Model",
                    selectedLabel = models.firstOrNull { it.first == model }?.second ?: model,
                    options = models,
                    onSelected = {
                        model = it
                        val allowed = GeminiClient.thinkingLevelsForModel(it).map { p -> p.first }
                        if (thinking !in allowed) thinking = "AUTO"
                    },
                )
                Spacer(Modifier.height(6.dp))
                OutlinedButton(
                    onClick = { onFetchLiveModels(apiKey) },
                    enabled = !isBusy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Load live models") }
                Spacer(Modifier.height(10.dp))
                SimpleDropdown(
                    label = "Thinking mode",
                    selectedLabel = validThinkingLevels.firstOrNull { it.first == thinking }?.second ?: thinking,
                    options = validThinkingLevels,
                    onSelected = { thinking = it },
                )
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Alert on purchases", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = localAlerts, onCheckedChange = { localAlerts = it })
                }
                Spacer(Modifier.height(10.dp))
                Button(onClick = { onSaveSettings(currentSettings()) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Save")
                }
            }
        }

        // 3. On-Device Real-Time Bank Alerts
        item {
            ExpandableSectionCard(
                title = "Real-Time Alerts",
                subtitle = "On-device Chase & wallet notifications",
                badgeText = if (notifListenerGranted && postNotifGranted) "On" else "Setup",
                isWarning = !notifListenerGranted || !postNotifGranted,
                initiallyExpanded = false,
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Bank notifications", style = MaterialTheme.typography.bodyMedium)
                    StatusPill(if (notifListenerGranted) "Active" else "Off", positive = notifListenerGranted, alert = !notifListenerGranted)
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Push alerts", style = MaterialTheme.typography.bodyMedium)
                    StatusPill(if (postNotifGranted) "Allowed" else "Off", positive = postNotifGranted, alert = !postNotifGranted)
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onOpenNotificationAccess, modifier = Modifier.weight(1f)) { Text("Bank Access") }
                    OutlinedButton(
                        onClick = { if (!postNotifGranted) onRequestPostNotifications() else onSendTestLocalNotif() },
                        modifier = Modifier.weight(1f),
                    ) { Text(if (!postNotifGranted) "Allow Alerts" else "Test Alert") }
                }
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = simText,
                    onValueChange = { simText = it },
                    label = { Text("Test notification") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { onSimulateCardAlert("Chase Alert", simText) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Simulate swipe") }
            }
        }

        // 4. Optional Gmail IMAP Sync
        item {
            ExpandableSectionCard(
                title = "Gmail Sync",
                subtitle = "Optional inbox scraper",
                badgeText = if (emailEnabled) "On" else "Off",
                initiallyExpanded = false,
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Background sync", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = emailEnabled, onCheckedChange = { emailEnabled = it })
                }
                Spacer(Modifier.height(10.dp))
                SimpleDropdown(
                    label = "Provider",
                    selectedLabel = imapHost,
                    options = listOf("imap.gmail.com" to "Gmail", "imap.mail.me.com" to "iCloud", "outlook.office365.com" to "Outlook"),
                    onSelected = { imapHost = it },
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(value = emailUser, onValueChange = { emailUser = it }, label = { Text("Email") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = emailPass,
                    onValueChange = { emailPass = it },
                    label = { Text("App password") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = {
                        onSaveSettings(currentSettings())
                        onSyncImapNow()
                    },
                    enabled = !isBusy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Save & sync now") }
            }
        }

        // 5. Data & Logs
        item {
            ExpandableSectionCard(
                title = "Data & Logs",
                subtitle = "${snap.alertLogs.size} alerts logged",
                initiallyExpanded = false,
            ) {
                snap.alertLogs.take(6).forEachIndexed { idx, log ->
                    if (idx > 0) HorizontalDivider(color = BorderHairline, modifier = Modifier.padding(vertical = 6.dp))
                    Text(log.title, fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodySmall)
                    Text(log.message, style = MaterialTheme.typography.bodySmall, color = InkSecondary)
                }
                Spacer(Modifier.height(12.dp))
                OutlinedButton(onClick = onClearChat, modifier = Modifier.fillMaxWidth()) { Text("Clear chat history") }
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = onClearAllData,
                    colors = ButtonDefaults.buttonColors(containerColor = AlertRed),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Clear all transactions & debts") }
            }
        }

        item { Spacer(Modifier.height(24.dp)) }
    }
}
