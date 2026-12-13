package com.budgetpilot.app.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import android.webkit.WebView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import com.budgetpilot.app.data.ChatThread
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import com.budgetpilot.app.data.ChatAttachmentDraft
import com.budgetpilot.app.ui.PendingAgentAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import com.budgetpilot.app.ui.theme.AlertRed
import com.budgetpilot.app.ui.theme.AlertRedSoft
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.budgetpilot.app.data.ChatMessage
import com.budgetpilot.app.ui.theme.BorderHairline
import com.budgetpilot.app.ui.theme.BrandAccent
import com.budgetpilot.app.ui.theme.BrandAccentSoft
import com.budgetpilot.app.ui.theme.InkPrimary
import com.budgetpilot.app.ui.theme.InkSecondary
import com.budgetpilot.app.ui.theme.SurfaceTint
import com.budgetpilot.app.ui.theme.SurfaceWhite
import org.json.JSONArray
import org.json.JSONObject

private fun formatChatTimestamp(raw: String): String {
    val clean = raw.trim().replace("T", " ").take(19)
    return runCatching {
        val dt = LocalDateTime.parse(clean, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
        dt.format(DateTimeFormatter.ofPattern("MMM d • h:mm a"))
    }.getOrElse {
        if (clean.length >= 16) clean.substring(5, 16) else clean
    }
}

private fun extractReplyQuote(content: String): Pair<String?, String> {
    if (!content.startsWith("> ")) return null to content
    val idx = content.indexOf("\n\n")
    return if (idx > 2) {
        content.substring(2, idx).trim() to content.substring(idx + 2).trim()
    } else {
        null to content
    }
}

private fun cleanCoachProse(raw: String): String {
    return raw
        .replace(Regex("""^\*\(Local Analytics Mode[^)]*\)\*\s*""", RegexOption.MULTILINE), "")
        .replace(Regex("""_\(Agent note:[^)]*\)_""", RegexOption.DOT_MATCHES_ALL), "")
        .replace(Regex("""\n{3,}"""), "\n\n")
        .trim()
}

@Composable
private fun FormattedChatText(
    raw: String,
    textColor: Color,
) {
    val cleaned = remember(raw) { cleanCoachProse(raw) }
    val annotated = remember(cleaned, textColor) {
        buildAnnotatedString {
            val lines = cleaned.split("\n")
            lines.forEachIndexed { lineIdx, rawLine ->
                if (lineIdx > 0) append("\n")
                var line = rawLine.trimEnd()
                val isHeading = line.trimStart().startsWith("#")
                if (isHeading) {
                    line = line.trimStart().trimStart('#').trim()
                } else if (line.trimStart().startsWith("- ") || line.trimStart().startsWith("* ")) {
                    line = "  •  " + line.trimStart().drop(2).trimStart()
                }

                if (isHeading) {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = textColor)) {
                        append(line.replace("**", ""))
                    }
                } else {
                    // Parse inline **bold** and *italic* cleanly
                    val tokenRegex = Regex("""(\*\*[^*]+\*\*|\*[^*]+\*|_[^_]+_)""")
                    var cursor = 0
                    for (m in tokenRegex.findAll(line)) {
                        if (m.range.first > cursor) {
                            append(line.substring(cursor, m.range.first))
                        }
                        val tok = m.value
                        when {
                            tok.startsWith("**") && tok.endsWith("**") -> {
                                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = textColor)) {
                                    append(tok.drop(2).dropLast(2))
                                }
                            }
                            (tok.startsWith("*") && tok.endsWith("*")) || (tok.startsWith("_") && tok.endsWith("_")) -> {
                                withStyle(SpanStyle(fontStyle = FontStyle.Italic, color = textColor.copy(alpha = 0.85f))) {
                                    append(tok.drop(1).dropLast(1))
                                }
                            }
                            else -> append(tok)
                        }
                        cursor = m.range.last + 1
                    }
                    if (cursor < line.length) {
                        append(line.substring(cursor))
                    }
                }
            }
        }
    }
    Text(
        text = annotated,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        color = textColor,
    )
}

@Composable
private fun GhostTypingIndicator() {
    val transition = rememberInfiniteTransition(label = "ghostTyping")
    val dotAlphas = (0..2).map { idx ->
        transition.animateFloat(
            initialValue = 0.18f,
            targetValue = 0.92f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 620, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
                initialStartOffset = StartOffset(idx * 180),
            ),
            label = "dotAlpha$idx",
        )
    }
    val dotOffsets = (0..2).map { idx ->
        transition.animateFloat(
            initialValue = 0f,
            targetValue = -4f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 620, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
                initialStartOffset = StartOffset(idx * 180),
            ),
            label = "dotOffset$idx",
        )
    }
    Surface(
        shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 6.dp, bottomEnd = 18.dp),
        color = SurfaceWhite.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, BorderHairline.copy(alpha = 0.7f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (i in 0..2) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .offset(y = dotOffsets[i].value.dp)
                        .alpha(dotAlphas[i].value)
                        .clip(CircleShape)
                        .background(InkSecondary),
                )
            }
        }
    }
}

private data class ParsedVizArtifact(
    val title: String,
    val html: String,
    val heightDp: Int,
)

private data class ParsedAttachmentMeta(
    val name: String,
    val mimeType: String,
    val sizeBytes: Long,
)

private fun wrapDarkHtmlDoc(frag: String): String {
    val low = frag.lowercase()
    if ("<html" in low || "<!doctype" in low) return frag
    return """<!DOCTYPE html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><style>*{box-sizing:border-box}html,body{margin:0;padding:0;background:#111317;color:#f8fafc;font-family:system-ui,-apple-system,sans-serif;overflow-x:hidden}svg{max-width:100%;height:auto;display:block}</style></head><body>$frag</body></html>"""
}

private fun parseMessageArtifacts(
    artifactsJson: String,
    rawBody: String,
    isAssistant: Boolean,
): Triple<String, List<ParsedVizArtifact>, List<ParsedAttachmentMeta>> {
    val vizList = mutableListOf<ParsedVizArtifact>()
    val attList = mutableListOf<ParsedAttachmentMeta>()
    if (artifactsJson.isNotBlank()) {
        runCatching {
            val obj = JSONObject(artifactsJson)
            val vArr = obj.optJSONArray("visualizations")
            if (vArr != null) {
                for (i in 0 until vArr.length()) {
                    val v = vArr.optJSONObject(i) ?: continue
                    val html = v.optString("html", "").trim()
                    if (html.isNotBlank()) {
                        vizList += ParsedVizArtifact(
                            title = v.optString("title", "Interactive Chart").ifBlank { "Interactive Chart" },
                            html = wrapDarkHtmlDoc(html),
                            heightDp = v.optInt("height", 340).coerceIn(220, 560),
                        )
                    }
                }
            }
            val aArr = obj.optJSONArray("attachments")
            if (aArr != null) {
                for (i in 0 until aArr.length()) {
                    val a = aArr.optJSONObject(i) ?: continue
                    val nm = a.optString("name", "").trim()
                    if (nm.isNotBlank()) {
                        attList += ParsedAttachmentMeta(
                            name = nm,
                            mimeType = a.optString("mime_type", ""),
                            sizeBytes = a.optLong("size", 0L),
                        )
                    }
                }
            }
        }
    }
    var cleaned = rawBody
    if (isAssistant) {
        // Fallback extractor if any legacy assistant message contains raw HTML/SVG inline
        val divIdx = Regex("""<div\b[^>]*style\s*=""", RegexOption.IGNORE_CASE).find(cleaned)?.range?.first ?: -1
        if (divIdx >= 0 && (cleaned.substring(divIdx).contains("<svg", ignoreCase = true) || cleaned.substring(divIdx).contains("<canvas", ignoreCase = true))) {
            val frag = cleaned.substring(divIdx).trim()
            vizList += ParsedVizArtifact("Interactive Chart", wrapDarkHtmlDoc(frag), 360)
            cleaned = cleaned.substring(0, divIdx).trim()
        }
    }
    return Triple(cleaned, vizList, attList)
}

private fun formatFileSize(bytes: Long): String {
    return when {
        bytes >= 1024 * 1024 -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024 -> "${bytes / 1024} KB"
        else -> "$bytes B"
    }
}

private fun readAttachmentFromUri(context: Context, uri: Uri): ChatAttachmentDraft? {
    val resolver = context.contentResolver
    var displayName = "attachment"
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) {
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0) displayName = c.getString(idx)?.takeIf { it.isNotBlank() } ?: displayName
        }
    }
    val mime = resolver.getType(uri)?.lowercase()?.trim()
        ?: when {
            displayName.endsWith(".pdf", true) -> "application/pdf"
            displayName.endsWith(".png", true) -> "image/png"
            displayName.endsWith(".jpg", true) || displayName.endsWith(".jpeg", true) -> "image/jpeg"
            displayName.endsWith(".csv", true) -> "text/csv"
            displayName.endsWith(".json", true) -> "application/json"
            displayName.endsWith(".txt", true) || displayName.endsWith(".md", true) -> "text/plain"
            else -> "application/octet-stream"
        }

    val rawBytes = resolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
    if (rawBytes.isEmpty()) return null

    // Auto-downscale large camera photos (>2.2 MB) so Tailscale/5G uploads stay fast
    var finalBytes = rawBytes
    var finalMime = mime
    if (mime.startsWith("image/") && rawBytes.size > 2_200_000) {
        runCatching {
            val bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
            if (bmp != null) {
                val maxDim = 1600
                val scale = minOf(1f, maxDim.toFloat() / maxOf(bmp.width, bmp.height).coerceAtLeast(1))
                val scaled = if (scale < 0.99f) {
                    Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1), (bmp.height * scale).toInt().coerceAtLeast(1), true)
                } else {
                    bmp
                }
                val baos = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, 84, baos)
                finalBytes = baos.toByteArray()
                finalMime = "image/jpeg"
                if (scaled !== bmp) scaled.recycle()
                bmp.recycle()
            }
        }
    }

    if (finalBytes.size > 11 * 1024 * 1024) return null
    val b64 = Base64.encodeToString(finalBytes, Base64.NO_WRAP)
    return ChatAttachmentDraft(
        name = displayName,
        mimeType = finalMime,
        sizeBytes = finalBytes.size.toLong(),
        dataBase64 = b64,
    )
}

@Composable
private fun HtmlVisualizationCard(
    viz: ParsedVizArtifact,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = Color(0xFF111317),
        border = BorderStroke(1.dp, BorderHairline),
        modifier = modifier,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SurfaceTint)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = viz.title,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = InkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "Live Chart",
                    style = MaterialTheme.typography.labelSmall,
                    color = BrandAccent,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            AndroidView(
                factory = { ctx ->
                    WebView(ctx).apply {
                        setBackgroundColor(android.graphics.Color.parseColor("#111317"))
                        settings.javaScriptEnabled = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.domStorageEnabled = false
                        settings.loadWithOverviewMode = true
                        settings.useWideViewPort = true
                        loadDataWithBaseURL(null, viz.html, "text/html", "UTF-8", null)
                    }
                },
                update = { wv ->
                    if (wv.tag != viz.html) {
                        wv.tag = viz.html
                        wv.loadDataWithBaseURL(null, viz.html, "text/html", "UTF-8", null)
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(viz.heightDp.dp),
            )
        }
    }
}

@Composable
fun CoachScreen(
    messages: List<ChatMessage>,
    threads: List<ChatThread> = emptyList(),
    activeThreadId: Long = 0L,
    pendingActions: List<PendingAgentAction> = emptyList(),
    isBusy: Boolean,
    isVoiceListening: Boolean = false,
    voicePartialText: String = "",
    speechState: String = "idle",
    speakingText: String = "",
    onSendChat: (String, Boolean, List<ChatAttachmentDraft>) -> Unit,
    onSelectThread: (Long) -> Unit = {},
    onCreateThread: () -> Unit = {},
    onRenameThread: (Long, String) -> Unit = { _, _ -> },
    onDeleteThread: (Long) -> Unit = {},
    onExecuteWidgetAction: (String) -> Unit,
    onConfirmAllActions: (List<Long>) -> Unit = {},
    onCancelAllActions: (List<Long>) -> Unit = {},
    onCancelAction: (Long) -> Unit = {},
    onStartVoiceInput: ((String) -> Unit) -> Unit,
    onSpeak: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var replyingTo by remember { mutableStateOf<ChatMessage?>(null) }
    var pendingAttachments by remember { mutableStateOf<List<ChatAttachmentDraft>>(emptyList()) }
    var showThreadsDialog by remember { mutableStateOf(false) }
    var renamingThread by remember { mutableStateOf<ChatThread?>(null) }
    var renameDraft by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                uris.take(6).mapNotNull { uri ->
                    runCatching { readAttachmentFromUri(context, uri) }.getOrNull()
                }
            }
            if (loaded.isNotEmpty()) {
                pendingAttachments = (pendingAttachments + loaded).take(6)
            }
        }
    }

    fun submitText(raw: String, speak: Boolean) {
        val clean = raw.trim()
        val atts = pendingAttachments
        if (clean.isBlank() && atts.isEmpty()) return
        val effective = clean.ifBlank { "Please analyze the attached file(s): ${atts.take(3).joinToString(", ") { it.name }}" }
        val q = replyingTo
        val finalMsg = if (q != null) {
            val snippet = cleanCoachProse(extractReplyQuote(q.content).second).replace("\n", " ").take(110)
            val who = if (q.role == "user") "You" else "Coach"
            "> $who: $snippet\n\n$effective"
        } else {
            effective
        }
        replyingTo = null
        pendingAttachments = emptyList()
        onSendChat(finalMsg, speak, atts)
    }

    val openPending = pendingActions.filter { it.status == "pending" }.sortedBy { it.id }
    LaunchedEffect(messages.size, openPending.size, isBusy) {
        val total = messages.size + (if (openPending.isNotEmpty()) 1 else 0) + (if (isBusy) 1 else 0)
        if (total > 0) {
            listState.animateScrollToItem(total)
        }
    }

    val activeThread = threads.firstOrNull { it.id == activeThreadId } ?: threads.firstOrNull()

    if (showThreadsDialog) {
        AlertDialog(
            onDismissRequest = { showThreadsDialog = false },
            containerColor = SurfaceWhite,
            title = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Chats", color = InkPrimary, style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = {
                        showThreadsDialog = false
                        onCreateThread()
                    }) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text(" New Chat")
                    }
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (threads.isEmpty()) {
                        Text("No chats yet.", color = InkSecondary, style = MaterialTheme.typography.bodySmall)
                    } else {
                        threads.forEach { t ->
                            val selected = t.id == activeThreadId
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) BrandAccentSoft else SurfaceTint,
                                border = BorderStroke(1.dp, if (selected) BrandAccent.copy(alpha = 0.5f) else BorderHairline),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        showThreadsDialog = false
                                        onSelectThread(t.id)
                                    },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = t.title,
                                            color = InkPrimary,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "${t.messageCount} messages",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = InkSecondary,
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            renamingThread = t
                                            renameDraft = t.title
                                        },
                                        modifier = Modifier.size(30.dp),
                                    ) {
                                        Icon(Icons.Default.Edit, contentDescription = "Rename", tint = InkSecondary, modifier = Modifier.size(16.dp))
                                    }
                                    IconButton(
                                        onClick = { onDeleteThread(t.id) },
                                        modifier = Modifier.size(30.dp),
                                    ) {
                                        Icon(Icons.Default.Delete, contentDescription = "Delete", tint = AlertRed, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showThreadsDialog = false }) { Text("Close") }
            },
        )
    }

    renamingThread?.let { target ->
        AlertDialog(
            onDismissRequest = { renamingThread = null },
            containerColor = SurfaceWhite,
            title = { Text("Rename Chat", color = InkPrimary) },
            text = {
                OutlinedTextField(
                    value = renameDraft,
                    onValueChange = { renameDraft = it },
                    singleLine = true,
                    label = { Text("Chat title") },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val next = renameDraft.trim()
                        if (next.isNotBlank()) onRenameThread(target.id, next)
                        renamingThread = null
                    },
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { renamingThread = null }) { Text("Cancel") }
            },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
    ) {
        // Sleek Thread Switcher Bar (Switch / Rename / Delete / + New Chat)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = SurfaceWhite,
                border = BorderStroke(1.dp, BorderHairline),
                modifier = Modifier
                    .weight(1f)
                    .clickable { showThreadsDialog = true },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = activeThread?.title ?: "Main Chat",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = InkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        Icons.Default.KeyboardArrowDown,
                        contentDescription = "Switch chats",
                        tint = InkSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Spacer(Modifier.size(8.dp))
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = BrandAccent,
                modifier = Modifier.clickable { onCreateThread() },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(Icons.Default.Add, contentDescription = "New chat", tint = Color.White, modifier = Modifier.size(16.dp))
                    Text("New", style = MaterialTheme.typography.labelMedium, color = Color.White, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        if (messages.isEmpty()) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Ask or modify anything", style = MaterialTheme.typography.headlineSmall, color = InkPrimary)
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AssistChip(onClick = { submitText("How much rent can I afford?", false) }, label = { Text("Rent tiers") })
                        AssistChip(onClick = { submitText("Show my inflation impact", false) }, label = { Text("Inflation") })
                        AssistChip(onClick = { submitText("Save $5000 for emergency fund", false) }, label = { Text("Add goal") })
                    }
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item { Spacer(Modifier.height(4.dp)) }
                items(messages.size) { idx ->
                    val m = messages[idx]
                    val isUser = m.role == "user"
                    val (quoteText, rawBodyText) = extractReplyQuote(m.content)
                    val (bodyText, vizArtifacts, attMetas) = remember(m.id, m.content, m.artifactsJson) {
                        parseMessageArtifacts(m.artifactsJson, rawBodyText, !isUser)
                    }
                    val timeStr = formatChatTimestamp(m.createdAt)
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(
                                topStart = 16.dp,
                                topEnd = 16.dp,
                                bottomStart = if (isUser) 16.dp else 4.dp,
                                bottomEnd = if (isUser) 4.dp else 16.dp,
                            ),
                            color = if (isUser) BrandAccent else SurfaceWhite,
                            border = if (isUser) null else BorderStroke(1.dp, BorderHairline),
                            modifier = Modifier.widthIn(min = 108.dp, max = if (isUser) 275.dp else 305.dp),
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                if (!quoteText.isNullOrBlank()) {
                                    Box(
                                        modifier = Modifier
                                            .padding(bottom = 6.dp)
                                            .clip(RoundedCornerShape(7.dp))
                                            .background(if (isUser) Color.Black.copy(alpha = 0.2f) else SurfaceTint)
                                            .padding(horizontal = 8.dp, vertical = 5.dp),
                                    ) {
                                        Text(
                                            text = "↩ $quoteText",
                                            fontSize = 11.5.sp,
                                            lineHeight = 15.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            color = if (isUser) Color.White.copy(alpha = 0.88f) else InkSecondary,
                                        )
                                    }
                                }
                                if (attMetas.isNotEmpty()) {
                                    Column(
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                        modifier = Modifier.padding(bottom = 6.dp),
                                    ) {
                                        attMetas.forEach { a ->
                                            val icon = when {
                                                a.mimeType.startsWith("image/") -> "🖼"
                                                a.mimeType.contains("pdf") -> "📄"
                                                else -> "📎"
                                            }
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(if (isUser) Color.Black.copy(alpha = 0.22f) else SurfaceTint)
                                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                            ) {
                                                Text(
                                                    text = "$icon ${a.name}" + if (a.sizeBytes > 0) " • ${formatFileSize(a.sizeBytes)}" else "",
                                                    fontSize = 11.5.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    color = if (isUser) Color.White else InkPrimary,
                                                )
                                            }
                                        }
                                    }
                                }
                                if (m.actionsApplied.isNotBlank()) {
                                    Box(
                                        modifier = Modifier
                                            .padding(bottom = 6.dp)
                                            .clip(RoundedCornerShape(7.dp))
                                            .background(BrandAccentSoft)
                                            .padding(horizontal = 8.dp, vertical = 3.dp),
                                    ) {
                                        Text(
                                            "✓ ${m.actionsApplied}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = BrandAccent,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                                FormattedChatText(
                                    raw = bodyText,
                                    textColor = if (isUser) Color.White else InkPrimary,
                                )
                                Spacer(Modifier.height(4.dp))
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Text(
                                        text = timeStr,
                                        fontSize = 10.5.sp,
                                        color = if (isUser) Color.White.copy(alpha = 0.72f) else InkSecondary,
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                        IconButton(
                                            onClick = { replyingTo = m },
                                            modifier = Modifier.size(22.dp),
                                        ) {
                                            Icon(
                                                Icons.AutoMirrored.Filled.Reply,
                                                contentDescription = "Reply",
                                                tint = if (isUser) Color.White.copy(alpha = 0.85f) else InkSecondary,
                                                modifier = Modifier.size(14.dp),
                                            )
                                        }
                                        if (!isUser) {
                                            val isThisAudio = speakingText == bodyText && speechState != "idle"
                                            IconButton(
                                                onClick = { onSpeak(bodyText) },
                                                modifier = Modifier.size(22.dp),
                                            ) {
                                                Icon(
                                                    imageVector = when {
                                                        isThisAudio && speechState == "playing" -> Icons.Default.Pause
                                                        isThisAudio && speechState == "paused" -> Icons.Default.PlayArrow
                                                        else -> Icons.AutoMirrored.Filled.VolumeUp
                                                    },
                                                    contentDescription = if (isThisAudio && speechState == "playing") "Pause" else "Speak",
                                                    tint = if (isThisAudio) BrandAccent else InkSecondary,
                                                    modifier = Modifier.size(14.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Live HTML/SVG Visualizations rendered cleanly in dark-mode WebView
                        if (!isUser && vizArtifacts.isNotEmpty()) {
                            vizArtifacts.forEach { viz ->
                                Spacer(Modifier.height(8.dp))
                                HtmlVisualizationCard(
                                    viz = viz,
                                    modifier = Modifier.fillMaxWidth(0.96f),
                                )
                            }
                        }

                        // Native Generative UI Widget rendered directly inside the chat stream
                        if (!isUser && m.widgetJson.isNotBlank()) {
                            Spacer(Modifier.height(8.dp))
                            ChatGenerativeWidget(
                                widgetJson = m.widgetJson,
                                onExecuteAction = onExecuteWidgetAction,
                                modifier = Modifier.fillMaxWidth(0.92f),
                            )
                        }
                    }
                }
                if (openPending.isNotEmpty()) {
                    item {
                        val count = openPending.size
                        val ids = openPending.map { it.id }
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = SurfaceWhite,
                            border = BorderStroke(1.dp, Color(0xFFFBBF24).copy(alpha = 0.55f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        if (count > 1) "CONFIRM $count CHANGES" else "CONFIRM CHANGE",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color(0xFFFBBF24),
                                        fontWeight = FontWeight.Bold,
                                    )
                                    Text(
                                        if (count > 1) "Review before applying" else "${openPending.first().action} • #${openPending.first().id}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = InkSecondary,
                                    )
                                }
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    openPending.forEach { act ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = if (count > 1) "• ${act.summary}" else act.summary,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = InkPrimary,
                                                )
                                                if (count > 1) {
                                                    Text(
                                                        text = "${act.action} • #${act.id}",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = InkSecondary,
                                                    )
                                                }
                                            }
                                            if (count > 1) {
                                                IconButton(
                                                    onClick = { onCancelAction(act.id) },
                                                    enabled = !isBusy,
                                                    modifier = Modifier.size(26.dp),
                                                ) {
                                                    Icon(
                                                        Icons.Default.Close,
                                                        contentDescription = "Skip change",
                                                        tint = InkSecondary,
                                                        modifier = Modifier.size(15.dp),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = { onConfirmAllActions(ids) },
                                        enabled = !isBusy,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text(
                                            if (count > 1) "Confirm All ($count)" else "Confirm & Apply",
                                            maxLines = 1,
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = { onCancelAllActions(ids) },
                                        enabled = !isBusy,
                                    ) {
                                        Text(if (count > 1) "Cancel All" else "Cancel", maxLines = 1)
                                    }
                                }
                            }
                        }
                    }
                }
                if (isBusy) {
                    item {
                        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                            GhostTypingIndicator()
                        }
                    }
                }
                item { Spacer(Modifier.height(8.dp)) }
            }
        }

        // Live Listening Indicator Banner
        if (isVoiceListening) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = AlertRedSoft,
                border = BorderStroke(1.dp, AlertRed.copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(AlertRed))
                    Text(
                        text = if (voicePartialText.isNotBlank()) voicePartialText else "Listening… speak now (tap mic to finish)",
                        style = MaterialTheme.typography.bodySmall,
                        color = InkPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // Quoted Reply Preview Bar (Manifold style)
        replyingTo?.let { q ->
            val who = if (q.role == "user") "You" else "Coach"
            val snippet = extractReplyQuote(q.content).second.replace("\n", " ")
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = SurfaceTint,
                border = BorderStroke(1.dp, BorderHairline),
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Replying to $who", style = MaterialTheme.typography.labelSmall, color = BrandAccent, fontWeight = FontWeight.SemiBold)
                        Text(snippet, style = MaterialTheme.typography.bodySmall, color = InkSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    IconButton(onClick = { replyingTo = null }, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Cancel reply", tint = InkSecondary, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }

        // Pending File Attachments Strip (Images, PDFs, Text/CSV)
        if (pendingAttachments.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                pendingAttachments.forEachIndexed { idx, att ->
                    val icon = when {
                        att.mimeType.startsWith("image/") -> "🖼"
                        att.mimeType.contains("pdf") -> "📄"
                        else -> "📎"
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = SurfaceTint,
                        border = BorderStroke(1.dp, BorderHairline),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        ) {
                            Text(
                                text = "$icon ${att.name} (${formatFileSize(att.sizeBytes)})",
                                style = MaterialTheme.typography.labelSmall,
                                color = InkPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 180.dp),
                            )
                            IconButton(
                                onClick = { pendingAttachments = pendingAttachments.filterIndexed { i, _ -> i != idx } },
                                modifier = Modifier.size(22.dp),
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "Remove file", tint = InkSecondary, modifier = Modifier.size(13.dp))
                            }
                        }
                    }
                }
            }
        }

        // Sleek Pill Input Bar (Attach + Mic + Text + Send)
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = SurfaceWhite,
            border = BorderStroke(1.dp, BorderHairline),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp, bottom = 12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                IconButton(
                    onClick = {
                        filePicker.launch(arrayOf("image/*", "application/pdf", "text/*", "application/json", "text/csv", "*/*"))
                    },
                    enabled = !isBusy,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        Icons.Default.AttachFile,
                        contentDescription = "Attach file",
                        tint = if (pendingAttachments.isNotEmpty()) BrandAccent else InkSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                }
                IconButton(
                    onClick = {
                        onStartVoiceInput { spoken ->
                            if (spoken.isNotBlank()) submitText(spoken, true)
                        }
                    },
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(if (isVoiceListening) AlertRed else Color.Transparent),
                ) {
                    Icon(
                        if (isVoiceListening) Icons.Default.Stop else Icons.Default.Mic,
                        contentDescription = if (isVoiceListening) "Stop listening" else "Voice input",
                        tint = if (isVoiceListening) Color.White else BrandAccent,
                        modifier = Modifier.size(20.dp),
                    )
                }
                TextField(
                    value = input,
                    onValueChange = { input = it },
                    placeholder = { Text("Message or attach file…", color = InkSecondary) },
                    singleLine = true,
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                    ),
                    modifier = Modifier.weight(1f),
                )
                val canSend = !isBusy && (input.isNotBlank() || pendingAttachments.isNotEmpty())
                IconButton(
                    enabled = canSend,
                    onClick = {
                        val txt = input
                        input = ""
                        submitText(txt, false)
                    },
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(if (canSend) BrandAccent else Color.Transparent),
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Send",
                        tint = if (canSend) Color.White else InkSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatGenerativeWidget(
    widgetJson: String,
    onExecuteAction: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val obj = remember(widgetJson) { runCatching { JSONObject(widgetJson) }.getOrNull() } ?: return
    val type = obj.optString("type").lowercase()
    val title = obj.optString("title")

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = SurfaceWhite,
        border = BorderStroke(1.dp, BorderHairline),
        modifier = modifier,
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            if (title.isNotBlank()) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = InkPrimary)
                Spacer(Modifier.height(10.dp))
            }

            when (type) {
                "metric_grid" -> {
                    val items = obj.optJSONArray("items") ?: JSONArray()
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        for (i in 0 until minOf(3, items.length())) {
                            val it = items.getJSONObject(i)
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(SurfaceTint)
                                    .padding(10.dp),
                            ) {
                                Text(it.optString("label"), style = MaterialTheme.typography.labelSmall, color = InkSecondary)
                                Spacer(Modifier.height(2.dp))
                                Text(it.optString("value"), fontWeight = FontWeight.Bold, fontSize = 15.sp, color = InkPrimary)
                                val sub = it.optString("sub")
                                if (sub.isNotBlank()) {
                                    Text(sub, style = MaterialTheme.typography.labelSmall, color = BrandAccent)
                                }
                            }
                        }
                    }
                }

                "bar_chart" -> {
                    val bars = obj.optJSONArray("bars") ?: JSONArray()
                    for (i in 0 until bars.length()) {
                        val b = bars.getJSONObject(i)
                        val v = b.optDouble("value", 0.0)
                        val m = b.optDouble("max", 1.0).coerceAtLeast(1.0)
                        val hl = b.optBoolean("highlight", false)
                        if (i > 0) Spacer(Modifier.height(10.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(b.optString("label"), style = MaterialTheme.typography.bodySmall, color = InkPrimary)
                            Text(fmtMoney(v), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = if (hl) BrandAccent else InkPrimary)
                        }
                        Spacer(Modifier.height(4.dp))
                        LinearProgressIndicator(
                            progress = { (v / m).toFloat().coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(99.dp)),
                            color = if (hl) BrandAccent else Color(0xFF94A3B8),
                            trackColor = SurfaceTint,
                        )
                    }
                }

                "goal_progress" -> {
                    val saved = obj.optDouble("saved", 0.0)
                    val target = obj.optDouble("target", 1.0).coerceAtLeast(1.0)
                    val req = obj.optDouble("monthly_required", 0.0)
                    val dt = obj.optString("target_date")
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("${fmtMoney(saved)} / ${fmtMoney(target)}", fontWeight = FontWeight.SemiBold, color = InkPrimary)
                        StatusPill("${fmtMoney(req)}/mo", positive = true)
                    }
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { (saved / target).toFloat().coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(99.dp)),
                        color = BrandAccent,
                        trackColor = SurfaceTint,
                    )
                    if (dt.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text("Target date: $dt", style = MaterialTheme.typography.labelSmall, color = InkSecondary)
                    }
                }

                "action_card" -> {
                    val sub = obj.optString("subtitle")
                    val btnLabel = obj.optString("button_label", "Apply")
                    val actionObj = obj.optJSONObject("action")
                    if (sub.isNotBlank()) {
                        Text(sub, style = MaterialTheme.typography.bodySmall, color = InkSecondary)
                        Spacer(Modifier.height(10.dp))
                    }
                    if (actionObj != null) {
                        Button(
                            onClick = { onExecuteAction(actionObj.toString()) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(btnLabel)
                        }
                    }
                }
            }
        }
    }
}
