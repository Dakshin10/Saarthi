package ai.saarthi.overlay

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import androidx.core.content.ContextCompat
import ai.saarthi.MainActivity
import ai.saarthi.accessibility.SaarthiAccessibilityService
import ai.saarthi.net.BackendClient
import ai.saarthi.net.TokenStore
import ai.saarthi.session.SessionCoordinator
import ai.saarthi.voice.ControlGrammar
import ai.saarthi.voice.FallbackRecognizer
import ai.saarthi.voice.Packetizer
import ai.saarthi.voice.TtsSpeaker
import ai.saarthi.voice.VoiceController
import ai.saarthi.voice.VoiceTurnRouter
import ai.saarthi.voice.WisprStreamer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray

/**
 * FloatingOverlayService — keeps the floating Saarthi orb + step card visible
 * when the user leaves the app to navigate Launcher / WhatsApp / Settings.
 */
class FloatingOverlayService : Service() {

    companion object {
        private const val CHANNEL_ID = "saarthi_floating_guide"
        private const val NOTIF_ID = 101

        const val ACTION_SHOW_BUBBLE = "ai.saarthi.ACTION_SHOW_BUBBLE"
        const val ACTION_START_GUIDANCE = "ai.saarthi.ACTION_START_GUIDANCE"
        const val ACTION_STOP_GUIDANCE = "ai.saarthi.ACTION_STOP_GUIDANCE"
        const val ACTION_START_VOICE = "ai.saarthi.ACTION_START_VOICE"
        const val ACTION_STOP_VOICE = "ai.saarthi.ACTION_STOP_VOICE"
        const val ACTION_TOGGLE_VOICE = "ai.saarthi.ACTION_TOGGLE_VOICE"
        const val EXTRA_STEPS_JSON = "steps_json"
        const val EXTRA_LANGUAGE = "language"
        const val EXTRA_COMPLETION_TEXT = "completion_text"
        const val EXTRA_BACKEND_URL = "backend_url"
        const val EXTRA_SESSION_ID = "session_id"
        const val EXTRA_DEVICE_JWT = "device_jwt"
        const val EXTRA_EVENT_SEQ = "event_seq"
        const val EXTRA_WS_URL = "ws_url"

        interface VoiceEventListener {
            fun onVoiceState(state: String)
            fun onVoiceTranscript(text: String, language: String?)
            fun onVoiceError(code: String)
        }

        @Volatile
        var voiceEventListener: VoiceEventListener? = null

        fun startVoice(
            context: Context,
            language: String = "en",
            backendUrl: String? = null,
            deviceJwt: String? = null,
            wsUrl: String? = null,
        ) {
            val intent = Intent(context, FloatingOverlayService::class.java).apply {
                action = ACTION_START_VOICE
                putExtra(EXTRA_LANGUAGE, language)
                putExtra(EXTRA_BACKEND_URL, backendUrl)
                putExtra(EXTRA_DEVICE_JWT, deviceJwt)
                putExtra(EXTRA_WS_URL, wsUrl)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopVoice(context: Context) {
            val intent = Intent(context, FloatingOverlayService::class.java).apply {
                action = ACTION_STOP_VOICE
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun toggleVoice(context: Context, language: String = "en") {
            val intent = Intent(context, FloatingOverlayService::class.java).apply {
                action = ACTION_TOGGLE_VOICE
                putExtra(EXTRA_LANGUAGE, language)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun startBubble(context: Context) {
            val intent = Intent(context, FloatingOverlayService::class.java).apply {
                action = ACTION_SHOW_BUBBLE
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun startGuidance(
            context: Context,
            stepsJson: String,
            language: String = "en",
            completionText: String = "",
            backendUrl: String? = null,
            sessionId: String? = null,
            deviceJwt: String? = null,
            eventSeq: Int = 0,
        ) {
            val intent = Intent(context, FloatingOverlayService::class.java).apply {
                action = ACTION_START_GUIDANCE
                putExtra(EXTRA_STEPS_JSON, stepsJson)
                putExtra(EXTRA_LANGUAGE, language)
                putExtra(EXTRA_COMPLETION_TEXT, completionText)
                putExtra(EXTRA_BACKEND_URL, backendUrl)
                putExtra(EXTRA_SESSION_ID, sessionId)
                putExtra(EXTRA_DEVICE_JWT, deviceJwt)
                putExtra(EXTRA_EVENT_SEQ, eventSeq)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FloatingOverlayService::class.java))
        }
    }

    private data class FallbackStep(val caption: String, val speechText: String)

    private var fallbackOverlay: OverlayManager? = null
    private var ttsSpeaker: TtsSpeaker? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val voiceCoordinator = SessionCoordinator()
    private val voiceRouter = VoiceTurnRouter(voiceCoordinator)
    private val tokenStore = TokenStore()
    private val fallbackRecognizer = FallbackRecognizer()
    private var voiceController: VoiceController? = null
    private var wisprStreamer: WisprStreamer? = null
    private var backendClient: BackendClient? = null
    private var configuredWsUrl: String = "wss://platform-api.wisprflow.ai/api/v1/dash/client_ws"
    private var steps: List<FallbackStep> = emptyList()
    private var activeLanguage: String = "en"
    private var completionText: String = ""
    private var currentIndex = 0
    private var cardVisible = true

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundCompat(includeMic: Boolean) {
        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val micGranted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED
            val fgsType = if (includeMic && micGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            } else {
                0
            }
            if (fgsType != 0) {
                runCatching { startForeground(NOTIF_ID, notif, fgsType) }
                    .onFailure { startForeground(NOTIF_ID, notif) }
                return
            }
        }
        startForeground(NOTIF_ID, notif)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val wantsMic = intent?.action == ACTION_START_VOICE || intent?.action == ACTION_TOGGLE_VOICE
        startForegroundCompat(includeMic = wantsMic)
        when (intent?.action) {
            ACTION_STOP_GUIDANCE -> {
                SaarthiAccessibilityService.instance?.stopGuidance()
                ttsSpeaker?.stop()
                fallbackOverlay?.hideAll()
                stopSelf()
            }
            ACTION_START_VOICE -> {
                activeLanguage = GuidedStrings.normalizeLang(intent.getStringExtra(EXTRA_LANGUAGE))
                val url = intent.getStringExtra(EXTRA_BACKEND_URL)
                val jwt = intent.getStringExtra(EXTRA_DEVICE_JWT)
                val ws = intent.getStringExtra(EXTRA_WS_URL)
                if (!url.isNullOrBlank()) {
                    backendClient = BackendClient(url, tokenStore).apply {
                        if (!jwt.isNullOrBlank()) setDeviceJwt(jwt)
                    }
                }
                if (!ws.isNullOrBlank()) configuredWsUrl = ws
                beginVoiceCapture()
            }
            ACTION_STOP_VOICE -> {
                stopVoiceCapture()
            }
            ACTION_TOGGLE_VOICE -> {
                activeLanguage = GuidedStrings.normalizeLang(intent.getStringExtra(EXTRA_LANGUAGE))
                if (voiceController?.isListening == true) {
                    stopVoiceCapture()
                } else {
                    beginVoiceCapture()
                }
            }
            ACTION_START_GUIDANCE -> {
                val stepsJson = intent.getStringExtra(EXTRA_STEPS_JSON) ?: "[]"
                activeLanguage = GuidedStrings.normalizeLang(intent.getStringExtra(EXTRA_LANGUAGE))
                completionText = intent.getStringExtra(EXTRA_COMPLETION_TEXT)
                    ?.takeIf { it.isNotBlank() }
                    ?: GuidedStrings.defaultDone(activeLanguage)
                val backendUrl = intent.getStringExtra(EXTRA_BACKEND_URL)
                val sessionId = intent.getStringExtra(EXTRA_SESSION_ID)
                val deviceJwt = intent.getStringExtra(EXTRA_DEVICE_JWT)
                val eventSeq = intent.getIntExtra(EXTRA_EVENT_SEQ, 0)

                steps = parseSteps(stepsJson)
                currentIndex = 0
                cardVisible = true

                val a11y = SaarthiAccessibilityService.instance
                if (a11y != null) {
                    fallbackOverlay?.hideAll()
                    a11y.startGuidance(
                        stepsJson = stepsJson,
                        language = activeLanguage,
                        completionText = completionText,
                        backendUrl = backendUrl,
                        sessionId = sessionId,
                        deviceJwt = deviceJwt,
                        eventSeq = eventSeq,
                    )
                } else if (Settings.canDrawOverlays(this)) {
                    ensureTts()
                    renderFallbackStep()
                }
            }
            ACTION_SHOW_BUBBLE -> {
                val a11y = SaarthiAccessibilityService.instance
                if (a11y != null) {
                    fallbackOverlay?.hideAll()
                    a11y.showBubbleOnly()
                } else if (Settings.canDrawOverlays(this)) {
                    ensureFallbackOverlay().showFloatingBubble(onTap = {
                        if (voiceController?.isListening == true) {
                            stopVoiceCapture()
                        } else {
                            beginVoiceCapture()
                        }
                    })
                }
            }
        }
        return START_STICKY
    }

    private fun ensureVoiceController(): VoiceController {
        val existing = voiceController
        if (existing != null) return existing
        val streamer = WisprStreamer(tokenStore) {
            val minted = backendClient?.mintVoiceToken()
            if (minted != null) {
                configuredWsUrl = minted.wsUrl
                tokenStore.store(minted.token, minted.expiresAtMs)
                minted.token
            } else {
                null
            }
        }.also { wisprStreamer = it }
        return VoiceController(ensureTts(), streamer, fallbackRecognizer).also { voiceController = it }
    }

    private fun beginVoiceCapture() {
        val micGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (!micGranted) {
            emitVoiceError("RECORD_AUDIO_DENIED")
            bringAppForward()
            return
        }
        val turn = voiceRouter.beginListening()
        emitVoiceState("LISTENING")
        updateBubbleState(MicBubbleView.BubbleState.LISTENING)

        val vc = ensureVoiceController()
        val langs = listOf(GuidedStrings.localeFor(activeLanguage).toLanguageTag(), "en-IN")
        wisprStreamer?.open(configuredWsUrl, langs, object : WisprStreamer.Listener {
            override fun onFinalTranscript(text: String, detectedLanguage: String?) {
                handleVoiceOutcome(voiceRouter.onTranscript(turn, text, detectedLanguage))
            }

            override fun onError(code: String) {
                handleVoiceOutcome(voiceRouter.onError(turn, code))
            }
        })

        vc.startListening(serviceScope, object : VoiceController.Callback {
            override fun onSilentMicDetected() {
                handleVoiceOutcome(voiceRouter.onError(turn, "SILENT_MIC"))
            }

            override fun onAccidentalTap() {
                handleVoiceOutcome(voiceRouter.onError(turn, "ACCIDENTAL_TAP"))
            }

            override fun onRepromptNoSpeech() {
                emitVoiceState("REPROMPT")
            }

            override fun onNoSpeechStop() {
                handleVoiceOutcome(voiceRouter.onError(turn, "NO_SPEECH"))
            }

            override fun onPacketReady(packet: Packetizer.Packet) {
                // Packetizer streams directly to WisprStreamer inside VoiceController.
            }
        })
    }

    private fun stopVoiceCapture() {
        voiceRouter.cancelVoice()
        voiceController?.stopListening()
        wisprStreamer?.close()
        emitVoiceState("IDLE")
        updateBubbleState(MicBubbleView.BubbleState.IDLE)
    }

    private fun handleVoiceOutcome(outcome: VoiceTurnRouter.Outcome) {
        mainHandler.post {
            when (outcome) {
                is VoiceTurnRouter.Outcome.IgnoredStaleTurn -> Unit
                is VoiceTurnRouter.Outcome.Command -> {
                    updateBubbleState(MicBubbleView.BubbleState.IDLE)
                    emitVoiceState("IDLE")
                    when (outcome.command) {
                        ControlGrammar.Command.STOP -> {
                            SaarthiAccessibilityService.instance?.stopGuidance()
                            ttsSpeaker?.stop()
                        }
                        ControlGrammar.Command.YES -> voiceCoordinator.onLocalYes()
                        else -> emitVoiceTranscript(outcome.command.name.lowercase(), activeLanguage)
                    }
                }
                is VoiceTurnRouter.Outcome.Utterance -> {
                    updateBubbleState(MicBubbleView.BubbleState.IDLE)
                    emitVoiceState("IDLE")
                    emitVoiceTranscript(outcome.text, outcome.language)
                }
                is VoiceTurnRouter.Outcome.Error -> {
                    updateBubbleState(MicBubbleView.BubbleState.IDLE)
                    emitVoiceState("ERROR")
                    emitVoiceError(outcome.code)
                }
            }
        }
    }

    private fun updateBubbleState(state: MicBubbleView.BubbleState) {
        if (SaarthiAccessibilityService.instance != null) {
            SaarthiAccessibilityService.instance?.updateBubbleState(state)
        } else {
            fallbackOverlay?.updateBubbleState(state)
        }
    }

    private fun emitVoiceState(state: String) {
        mainHandler.post { voiceEventListener?.onVoiceState(state) }
    }

    private fun emitVoiceTranscript(text: String, language: String?) {
        mainHandler.post { voiceEventListener?.onVoiceTranscript(text, language) }
    }

    private fun emitVoiceError(code: String) {
        mainHandler.post { voiceEventListener?.onVoiceError(code) }
    }

    private fun parseSteps(stepsJson: String): List<FallbackStep> = runCatching {
        val arr = JSONArray(stepsJson)
        (0 until arr.length()).map { i ->
            val obj = arr.getJSONObject(i)
            val cap = obj.optString("caption", "Next step")
            val speech = obj.optString("speechText", cap).ifBlank { cap }
            FallbackStep(caption = cap, speechText = speech)
        }
    }.getOrDefault(emptyList())

    private fun ensureFallbackOverlay(): OverlayManager {
        return fallbackOverlay ?: OverlayManager(this).also { fallbackOverlay = it }
    }

    private fun ensureTts(): TtsSpeaker {
        return ttsSpeaker ?: TtsSpeaker(this) { VoiceController.isAnyListening }.also {
            it.init()
            ttsSpeaker = it
        }
    }

    private fun renderFallbackStep() {
        if (steps.isEmpty() || !Settings.canDrawOverlays(this)) return
        val idx = currentIndex.coerceIn(0, steps.lastIndex)
        val step = steps[idx]
        ensureTts().speak(step.speechText, GuidedStrings.localeFor(activeLanguage))
        ensureFallbackOverlay().showStep(
            stepIndex = idx + 1,
            stepTotal = steps.size,
            captionText = step.caption,
            targetBoundsPx = null,
            language = activeLanguage,
            onRepeat = { ensureTts().speak(step.speechText, GuidedStrings.localeFor(activeLanguage)) },
            onBack = {
                if (currentIndex > 0) {
                    currentIndex--
                    renderFallbackStep()
                }
            },
            onStop = {
                ttsSpeaker?.stop()
                fallbackOverlay?.stopGuidanceAndRestoreBubble { bringAppForward() }
            },
        )
    }

    private fun bringAppForward() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(intent)
    }

    override fun onDestroy() {
        voiceController?.stopListening()
        wisprStreamer?.close()
        serviceScope.cancel()
        SaarthiAccessibilityService.instance?.stopGuidance()
        fallbackOverlay?.hideAll()
        ttsSpeaker?.shutdown()
        ttsSpeaker = null
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val chan = NotificationChannel(
                CHANNEL_ID,
                "Saarthi Floating Guide",
                NotificationManager.IMPORTANCE_LOW,
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(chan)
        }
        val pi = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle("Saarthi is ready")
            .setContentText("Tap the floating bubble anytime for guidance")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pi)
            .build()
    }
}
