package com.budgetpilot.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.budgetpilot.app.notifications.BankNotificationListener
import com.budgetpilot.app.notifications.DailySummaryWorker
import com.budgetpilot.app.notifications.LocalAlertNotifier
import com.budgetpilot.app.ui.BudgetPilotApp
import com.budgetpilot.app.ui.BudgetPilotViewModel
import com.budgetpilot.app.ui.theme.BudgetPilotTheme
import java.util.Locale

class MainActivity : ComponentActivity() {

    private val budgetVm: BudgetPilotViewModel by viewModels()
    private var voiceEngine: TextToSpeech? = null
    private var voiceReady = false
    private var speechRecognizer: SpeechRecognizer? = null
    private var pendingTranscriptCallback: ((String) -> Unit)? = null

    private var bankListenerActive by mutableStateOf(false)
    private var pushPermissionGranted by mutableStateOf(false)
    private var isVoiceListening by mutableStateOf(false)
    private var voicePartialText by mutableStateOf("")

    // Sentence-chunked TTS state for real Pause / Resume / Stop
    private var speechState by mutableStateOf("idle") // "idle" | "playing" | "paused"
    private var speakingText by mutableStateOf("")
    private var speechChunks: List<String> = emptyList()
    private var speechChunkIndex: Int = 0
    private var speechSessionId: Long = 0L

    private val pushPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        pushPermissionGranted = granted
    }

    private val audioPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            pendingTranscriptCallback?.let { startInlineSpeechRecognition(it) }
        } else {
            Toast.makeText(this, "Microphone permission is needed for Speech mode.", Toast.LENGTH_SHORT).show()
            pendingTranscriptCallback = null
        }
    }

    private val speechFallbackLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { activityResult ->
        isVoiceListening = false
        voicePartialText = ""
        val matches = activityResult.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
        val phrase = matches?.firstOrNull().orEmpty().trim()
        if (phrase.isNotEmpty()) {
            pendingTranscriptCallback?.invoke(phrase)
        }
        pendingTranscriptCallback = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )

        LocalAlertNotifier.ensureChannels(this)
        DailySummaryWorker.schedule(this)
        val saved = com.budgetpilot.app.data.BudgetPilotDbHelper.getInstance(this).getSettings()
        if (saved.cdcEnabled && saved.cdcServerUrl.isNotBlank()) {
            com.budgetpilot.app.notifications.CdcSyncService.start(this)
        }
        syncPermissionFlags()

        voiceEngine = TextToSpeech(this) { code ->
            if (code == TextToSpeech.SUCCESS) {
                voiceEngine?.language = Locale.US
                voiceEngine?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        val parts = utteranceId?.split("_") ?: return
                        if (parts.size == 4 && parts[0] == "bp" && parts[1] == "c") {
                            val sess = parts[2].toLongOrNull() ?: return
                            val idx = parts[3].toIntOrNull() ?: return
                            if (sess == speechSessionId) {
                                speechChunkIndex = idx
                            }
                        }
                    }

                    override fun onDone(utteranceId: String?) {
                        val parts = utteranceId?.split("_") ?: return
                        if (parts.size == 4 && parts[0] == "bp" && parts[1] == "c") {
                            val sess = parts[2].toLongOrNull() ?: return
                            val idx = parts[3].toIntOrNull() ?: return
                            if (sess == speechSessionId && idx >= speechChunks.lastIndex) {
                                runOnUiThread {
                                    if (sess == speechSessionId) {
                                        speechState = "idle"
                                        speakingText = ""
                                        speechChunks = emptyList()
                                        speechChunkIndex = 0
                                    }
                                }
                            }
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        runOnUiThread {
                            if (speechState == "playing") {
                                speechState = "idle"
                                speakingText = ""
                            }
                        }
                    }
                })
                voiceReady = true
            }
        }

        setContent {
            BudgetPilotTheme {
                BudgetPilotApp(
                    viewModel = budgetVm,
                    notifListenerGranted = bankListenerActive,
                    postNotifGranted = pushPermissionGranted,
                    isVoiceListening = isVoiceListening,
                    voicePartialText = voicePartialText,
                    speechState = speechState,
                    speakingText = speakingText,
                    onStartVoiceInput = { callback -> toggleVoiceInput(callback) },
                    onSpeak = { prose -> readOutLoud(prose) },
                    onTogglePauseSpeech = { togglePauseSpeech() },
                    onStopSpeech = { stopSpeech() },
                    onOpenNotificationAccess = {
                        startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    },
                    onRequestPostNotifications = { askPushPermission() },
                    onOpenUrl = { url ->
                        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                    },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        syncPermissionFlags()
        com.budgetpilot.app.notifications.CdcSyncService.ensureRunning(this)
        budgetVm.onAppResumed()
    }

    override fun onDestroy() {
        stopInlineSpeech()
        voiceEngine?.stop()
        voiceEngine?.shutdown()
        super.onDestroy()
    }

    private fun syncPermissionFlags() {
        bankListenerActive = BankNotificationListener.isListenerEnabled(this)
        pushPermissionGranted = LocalAlertNotifier.hasNotificationPermission(this)
    }

    private fun askPushPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pushPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            pushPermissionGranted = true
        }
    }

    private fun stopInlineSpeech() {
        runCatching { speechRecognizer?.stopListening() }
        runCatching { speechRecognizer?.destroy() }
        speechRecognizer = null
        isVoiceListening = false
        voicePartialText = ""
    }

    private fun toggleVoiceInput(callback: (String) -> Unit) {
        if (isVoiceListening) {
            val captured = voicePartialText.trim()
            stopInlineSpeech()
            if (captured.isNotBlank()) {
                callback(captured)
            }
            return
        }
        pendingTranscriptCallback = callback
        val hasAudio = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!hasAudio) {
            audioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        startInlineSpeechRecognition(callback)
    }

    private fun startInlineSpeechRecognition(callback: (String) -> Unit) {
        stopSpeech()
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            val voiceIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.US)
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Ask Daikoku")
            }
            runCatching { speechFallbackLauncher.launch(voiceIntent) }
            return
        }

        stopInlineSpeech()
        val sr = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer = sr
        isVoiceListening = true
        voicePartialText = ""

        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                isVoiceListening = true
            }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()
                if (partial.isNotBlank()) {
                    voicePartialText = partial
                }
            }
            override fun onResults(results: Bundle?) {
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val finalPhrase = matches?.firstOrNull().orEmpty().trim().ifBlank { voicePartialText.trim() }
                stopInlineSpeech()
                if (finalPhrase.isNotBlank()) {
                    callback(finalPhrase)
                }
                pendingTranscriptCallback = null
            }
            override fun onError(error: Int) {
                val partial = voicePartialText.trim()
                stopInlineSpeech()
                if (partial.isNotBlank()) {
                    callback(partial)
                } else if (error != SpeechRecognizer.ERROR_CLIENT) {
                    val hint = when (error) {
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Grant microphone permission in Android Settings."
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Didn't catch speech — tap mic and speak right away."
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Speech network error — check connection."
                        else -> "Speech recognizer error ($error) — try again."
                    }
                    Toast.makeText(this@MainActivity, hint, Toast.LENGTH_SHORT).show()
                }
                pendingTranscriptCallback = null
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.US.toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2200L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
        }
        sr.startListening(intent)
    }

    private fun readOutLoud(prose: String) {
        if (!voiceReady) return
        // Tapping the same message while playing/paused toggles pause/resume
        if (prose == speakingText && speechState != "idle") {
            togglePauseSpeech()
            return
        }
        val cleaned = prose
            .replace(Regex("\\*\\(Local Analytics Mode[^)]*\\)\\*"), "")
            .replace(Regex("_\\(Agent note:[^)]*\\)_"), "")
            .replace("**", "")
            .replace("*", "")
            .replace("`", "")
            .replace("#", "")
            .trim()
        if (cleaned.isBlank()) return

        val rawParts = cleaned.split(Regex("(?<=[.!?\\n])\\s+"))
            .map { it.trim() }
            .filter { it.isNotBlank() }
        speechChunks = if (rawParts.isEmpty()) listOf(cleaned) else rawParts
        speechChunkIndex = 0
        speakingText = prose
        speechState = "playing"
        enqueueSpeechFrom(0)
    }

    private fun enqueueSpeechFrom(startIdx: Int) {
        val engine = voiceEngine ?: return
        val session = ++speechSessionId
        engine.stop()
        val safeStart = startIdx.coerceIn(0, (speechChunks.size - 1).coerceAtLeast(0))
        for (i in safeStart until speechChunks.size) {
            val mode = if (i == safeStart) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            engine.speak(speechChunks[i], mode, null, "bp_c_${session}_$i")
        }
    }

    private fun togglePauseSpeech() {
        when (speechState) {
            "playing" -> {
                speechSessionId++
                voiceEngine?.stop()
                speechState = "paused"
            }
            "paused" -> {
                if (speechChunks.isNotEmpty() && speechChunkIndex < speechChunks.size) {
                    speechState = "playing"
                    enqueueSpeechFrom(speechChunkIndex)
                } else {
                    stopSpeech()
                }
            }
        }
    }

    private fun stopSpeech() {
        speechSessionId++
        voiceEngine?.stop()
        speechState = "idle"
        speakingText = ""
        speechChunks = emptyList()
        speechChunkIndex = 0
    }
}
