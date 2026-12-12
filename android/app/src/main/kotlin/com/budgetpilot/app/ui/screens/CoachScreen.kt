package com.budgetpilot.app.ui.screens

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.OutlinedButton
import com.budgetpilot.app.ui.PendingAgentAction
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

@Composable
fun CoachScreen(
    messages: List<ChatMessage>,
    pendingActions: List<PendingAgentAction> = emptyList(),
    isBusy: Boolean,
    isVoiceListening: Boolean = false,
    voicePartialText: String = "",
    speechState: String = "idle",
    speakingText: String = "",
    onSendChat: (String, Boolean) -> Unit,
    onExecuteWidgetAction: (String) -> Unit,
    onConfirmAllActions: (List<Long>) -> Unit = {},
    onCancelAllActions: (List<Long>) -> Unit = {},
    onCancelAction: (Long) -> Unit = {},
    onStartVoiceInput: ((String) -> Unit) -> Unit,
    onSpeak: (String) -> Unit,
) {
    var input by remember { mutableStateOf("") }
    var replyingTo by remember { mutableStateOf<ChatMessage?>(null) }
    val listState = rememberLazyListState()

    fun submitText(raw: String, speak: Boolean) {
        val clean = raw.trim()
        if (clean.isBlank()) return
        val q = replyingTo
        val finalMsg = if (q != null) {
            val snippet = cleanCoachProse(extractReplyQuote(q.content).second).replace("\n", " ").take(110)
            val who = if (q.role == "user") "You" else "Coach"
            "> $who: $snippet\n\n$clean"
        } else {
            clean
        }
        replyingTo = null
        onSendChat(finalMsg, speak)
    }

    val openPending = pendingActions.filter { it.status == "pending" }.sortedBy { it.id }
    LaunchedEffect(messages.size, openPending.size, isBusy) {
        val total = messages.size + (if (openPending.isNotEmpty()) 1 else 0) + (if (isBusy) 1 else 0)
        if (total > 0) {
            listState.animateScrollToItem(total)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
    ) {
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
                    val (quoteText, bodyText) = extractReplyQuote(m.content)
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

        // Sleek Pill Input Bar (Mic + Text + Send)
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
                        onStartVoiceInput { spoken ->
                            if (spoken.isNotBlank()) submitText(spoken, true)
                        }
                    },
                    modifier = Modifier
                        .size(38.dp)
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
                    placeholder = { Text("Message or command...", color = InkSecondary) },
                    singleLine = true,
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                    ),
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    enabled = !isBusy && input.isNotBlank(),
                    onClick = {
                        val txt = input
                        input = ""
                        submitText(txt, false)
                    },
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(if (!isBusy && input.isNotBlank()) BrandAccent else Color.Transparent),
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Send",
                        tint = if (!isBusy && input.isNotBlank()) Color.White else InkSecondary,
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
