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
import android.util.Log
import androidx.core.content.ContextCompat
import ai.saarthi.BuildConfig
import ai.saarthi.MainActivity
import ai.saarthi.accessibility.SaarthiAccessibilityService
import ai.saarthi.net.BackendClient
import ai.saarthi.net.TokenStore
import ai.saarthi.session.SessionCoordinator
import ai.saarthi.task.AssetTaskRepository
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
import org.json.JSONArray

/**
 * FloatingOverlayService — keeps the floating Saarthi orb + step card visible
 * when the user leaves the app to navigate Launcher / WhatsApp / Settings,
 * and owns the foreground-microphone Wispr Flow capture lifecycle.
 */
class FloatingOverlayService : Service() {

    companion object {
        private const val CHANNEL_ID = "saarthi_floating_guide"
        private const val NOTIF_ID = 101

        const val ACTION_SHOW_BUBBLE = "ai.saarthi.ACTION_SHOW_BUBBLE"
        const val ACTION_START_GUIDANCE = "ai.saarthi.ACTION_START_GUIDANCE"
        const val ACTION_STOP_GUIDANCE = "ai.saarthi.ACTION_STOP_GUIDANCE"
        const val ACTION_START_VOICE = "ai.saarthi.ACTION_START_VOICE"
        const val ACTION_START_ANDROID_VOICE = "ai.saarthi.ACTION_START_ANDROID_VOICE"
        const val ACTION_STOP_VOICE = "ai.saarthi.ACTION_STOP_VOICE"
        const val ACTION_TOGGLE_VOICE = "ai.saarthi.ACTION_TOGGLE_VOICE"
        private const val VOICE_LOG_TAG = "SaarthiVoice"
        const val EXTRA_STEPS_JSON = "steps_json"
        const val EXTRA_LANGUAGE = "language"
        const val EXTRA_COMPLETION_TEXT = "completion_text"
        const val EXTRA_BACKEND_URL = "backend_url"
        const val EXTRA_SESSION_ID = "session_id"
        const val EXTRA_DEVICE_JWT = "device_jwt"
        const val EXTRA_EVENT_SEQ = "event_seq"
        const val EXTRA_WS_URL = "ws_url"

        private val WISPR_ERROR_CODES = setOf(
            "WS_FAILURE",
            "AUTH_REFRESH_FAILED",
            "TOKEN_UNAVAILABLE",
            "RESULT_TIMEOUT",
            "WISPR_ERROR",
        )

        interface VoiceEventListener {
            fun onVoiceState(state: String)
            fun onVoiceTranscript(text: String, language: String?, provider: String)
            fun onVoiceError(code: String, provider: String)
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

        fun startAndroidFallbackVoice(
            context: Context,
            language: String = "en",
        ) {
            val intent = Intent(context, FloatingOverlayService::class.java).apply {
                action = ACTION_START_ANDROID_VOICE
                putExtra(EXTRA_LANGUAGE, language)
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

        fun toggleVoice(
            context: Context,
            language: String = "en",
            backendUrl: String? = null,
            deviceJwt: String? = null,
        ) {
            val intent = Intent(context, FloatingOverlayService::class.java).apply {
                action = ACTION_TOGGLE_VOICE
                putExtra(EXTRA_LANGUAGE, language)
                if (!backendUrl.isNullOrBlank()) putExtra(EXTRA_BACKEND_URL, backendUrl)
                if (!deviceJwt.isNullOrBlank()) putExtra(EXTRA_DEVICE_JWT, deviceJwt)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun startBubble(
            context: Context,
            language: String? = null,
            backendUrl: String? = null,
            deviceJwt: String? = null,
        ) {
            val intent = Intent(context, FloatingOverlayService::class.java).apply {
                action = ACTION_SHOW_BUBBLE
                if (!language.isNullOrBlank()) putExtra(EXTRA_LANGUAGE, language)
                if (!backendUrl.isNullOrBlank()) putExtra(EXTRA_BACKEND_URL, backendUrl)
                if (!deviceJwt.isNullOrBlank()) putExtra(EXTRA_DEVICE_JWT, deviceJwt)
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
    private val tokenStore by lazy {
        TokenStore(object : TokenStore.JwtPersistence {
            private val prefs by lazy { getSharedPreferences("saarthi_auth", MODE_PRIVATE) }
            override fun load(): String? = prefs.getString("device_jwt", null)
            override fun save(jwt: String) {
                prefs.edit().putString("device_jwt", jwt).apply()
            }
            override fun clear() {
                prefs.edit().remove("device_jwt").apply()
            }
        })
    }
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
    private var lastTriggerFromBubble = false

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

    private fun applyBackendExtras(intent: Intent?) {
        val url = intent?.getStringExtra(EXTRA_BACKEND_URL)
            ?.takeIf { it.isNotBlank() }
            ?: BuildConfig.SAARTHI_BACKEND_URL.takeIf { it.isNotBlank() }
        val jwt = intent?.getStringExtra(EXTRA_DEVICE_JWT)?.takeIf { it.isNotBlank() }
        if (!jwt.isNullOrBlank()) {
            tokenStore.setDeviceJwt(jwt)
        }
        val activeJwt = jwt ?: tokenStore.getDeviceJwt()
        if (!url.isNullOrBlank()) {
            backendClient = BackendClient(url, tokenStore).apply {
                if (!activeJwt.isNullOrBlank()) setDeviceJwt(activeJwt)
            }
        } else if (!activeJwt.isNullOrBlank()) {
            backendClient?.setDeviceJwt(activeJwt)
        }
        val ws = intent?.getStringExtra(EXTRA_WS_URL)
        if (!ws.isNullOrBlank()) configuredWsUrl = ws
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val wantsMic = intent?.action == ACTION_START_VOICE ||
            intent?.action == ACTION_START_ANDROID_VOICE ||
            intent?.action == ACTION_TOGGLE_VOICE
        startForegroundCompat(includeMic = wantsMic)
        when (intent?.action) {
            ACTION_STOP_GUIDANCE -> {
                SaarthiAccessibilityService.instance?.stopGuidance()
                ttsSpeaker?.stop()
                fallbackOverlay?.hideAll()
                stopSelf()
            }
            ACTION_START_VOICE -> {
                lastTriggerFromBubble = false
                activeLanguage = GuidedStrings.normalizeLang(intent.getStringExtra(EXTRA_LANGUAGE))
                SaarthiAccessibilityService.instance?.updateLanguage(activeLanguage)
                applyBackendExtras(intent)
                beginVoiceCapture()
            }
            ACTION_START_ANDROID_VOICE -> {
                lastTriggerFromBubble = false
                activeLanguage = GuidedStrings.normalizeLang(intent.getStringExtra(EXTRA_LANGUAGE))
                SaarthiAccessibilityService.instance?.updateLanguage(activeLanguage)
                beginAndroidFallbackCapture()
            }
            ACTION_STOP_VOICE -> {
                stopVoiceCapture()
            }
            ACTION_TOGGLE_VOICE -> {
                lastTriggerFromBubble = true
                activeLanguage = GuidedStrings.normalizeLang(intent.getStringExtra(EXTRA_LANGUAGE))
                SaarthiAccessibilityService.instance?.updateLanguage(activeLanguage)
                applyBackendExtras(intent)
                if (voiceController?.isListening == true) {
                    stopVoiceCapture()
                } else {
                    beginVoiceCapture()
                }
            }
            ACTION_START_GUIDANCE -> {
                val stepsJson = intent.getStringExtra(EXTRA_STEPS_JSON) ?: "[]"
                activeLanguage = GuidedStrings.normalizeLang(intent.getStringExtra(EXTRA_LANGUAGE))
                SaarthiAccessibilityService.instance?.updateLanguage(activeLanguage)
                completionText = intent.getStringExtra(EXTRA_COMPLETION_TEXT)
                    ?.takeIf { it.isNotBlank() }
                    ?: GuidedStrings.defaultDone(activeLanguage)
                val backendUrl = intent.getStringExtra(EXTRA_BACKEND_URL)
                val sessionId = intent.getStringExtra(EXTRA_SESSION_ID)
                val deviceJwt = intent.getStringExtra(EXTRA_DEVICE_JWT)
                val eventSeq = intent.getIntExtra(EXTRA_EVENT_SEQ, 0)
                applyBackendExtras(intent)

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
                intent.getStringExtra(EXTRA_LANGUAGE)?.let {
                    activeLanguage = GuidedStrings.normalizeLang(it)
                    SaarthiAccessibilityService.instance?.updateLanguage(activeLanguage)
                }
                applyBackendExtras(intent)
                val a11y = SaarthiAccessibilityService.instance
                if (a11y != null) {
                    fallbackOverlay?.hideAll()
                    a11y.showBubbleOnly()
                } else if (Settings.canDrawOverlays(this)) {
                    ensureFallbackOverlay().showFloatingBubble(onTap = {
                        lastTriggerFromBubble = true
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

    private suspend fun mintWisprToken(): String? {
        val client = backendClient ?: return null
        if (tokenStore.getDeviceJwt().isNullOrBlank()) {
            val registeredJwt = runCatching {
                client.registerDevice("0.1.0", Build.VERSION.SDK_INT, Build.MODEL ?: "android")
            }.getOrNull()
            if (!registeredJwt.isNullOrBlank()) {
                tokenStore.setDeviceJwt(registeredJwt)
                client.setDeviceJwt(registeredJwt)
            }
        } else {
            tokenStore.getDeviceJwt()?.let { client.setDeviceJwt(it) }
        }
        val minted = runCatching { client.mintVoiceToken() }.getOrNull() ?: return null
        configuredWsUrl = minted.wsUrl
        tokenStore.store(minted.token, minted.expiresAtMs)
        return minted.token
    }

    private fun ensureVoiceController(): VoiceController {
        val existing = voiceController
        if (existing != null) return existing
        val streamer = WisprStreamer(
            tokenStore = tokenStore,
            onRefreshToken = { mintWisprToken() },
            wsUrlOverride = { configuredWsUrl },
        ).also { wisprStreamer = it }
        return VoiceController(ensureTts(), streamer, fallbackRecognizer).also { voiceController = it }
    }

    private fun beginVoiceCapture() {
        fallbackRecognizer.cancelAndroidSpeech()
        val micGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (!micGranted) {
            runCatching { Log.w(VOICE_LOG_TAG, "voice_error provider=wispr code=RECORD_AUDIO_DENIED") }
            emitVoiceState("ERROR")
            emitVoiceError("RECORD_AUDIO_DENIED", VoiceTurnRouter.PROVIDER_WISPR)
            if (lastTriggerFromBubble || voiceEventListener == null) {
                ensureTts().speak(GuidedStrings.micOff(activeLanguage), GuidedStrings.localeFor(activeLanguage))
            }
            bringAppForward()
            return
        }

        // Wispr Flow is ALWAYS the primary/default STT provider.
        // Do not auto-switch to Android SpeechRecognizer on missing backend/token;
        // emit TOKEN_UNAVAILABLE so the user can explicitly choose Android voice, retry Wispr, or type.
        if (tokenStore.needsRefresh() && backendClient == null) {
            runCatching { Log.w(VOICE_LOG_TAG, "voice_error provider=wispr code=TOKEN_UNAVAILABLE") }
            emitVoiceState("ERROR")
            emitVoiceError("TOKEN_UNAVAILABLE", VoiceTurnRouter.PROVIDER_WISPR)
            updateBubbleState(MicBubbleView.BubbleState.IDLE)
            if (lastTriggerFromBubble || voiceEventListener == null) {
                ensureTts().speak(
                    GuidedStrings.wisprUnavailable(activeLanguage),
                    GuidedStrings.localeFor(activeLanguage),
                )
            }
            return
        }

        val turn = voiceRouter.beginListening(VoiceTurnRouter.PROVIDER_WISPR)
        runCatching { Log.i(VOICE_LOG_TAG, "voice_start provider=wispr lang=$activeLanguage") }
        emitVoiceState("LISTENING")
        updateBubbleState(MicBubbleView.BubbleState.LISTENING)

        val vc = ensureVoiceController()
        val langs = listOf(GuidedStrings.localeFor(activeLanguage).toLanguageTag(), "en-IN").distinct()
        wisprStreamer?.open(configuredWsUrl, langs, object : WisprStreamer.Listener {
            override fun onFinalTranscript(text: String, detectedLanguage: String?) {
                handleVoiceOutcome(turn, voiceRouter.onTranscript(turn, text, detectedLanguage))
            }

            override fun onError(code: String) {
                handleVoiceOutcome(turn, voiceRouter.onError(turn, code))
            }
        })

        vc.startListening(serviceScope, object : VoiceController.Callback {
            override fun onSilentMicDetected() {
                wisprStreamer?.close()
                handleVoiceOutcome(turn, voiceRouter.onError(turn, "SILENT_MIC"))
            }

            override fun onAccidentalTap() {
                wisprStreamer?.close()
                handleVoiceOutcome(turn, voiceRouter.onError(turn, "ACCIDENTAL_TAP"))
            }

            override fun onRepromptNoSpeech() {
                emitVoiceState("REPROMPT")
            }

            override fun onNoSpeechStop() {
                wisprStreamer?.close()
                handleVoiceOutcome(turn, voiceRouter.onError(turn, "NO_SPEECH"))
            }

            override fun onRecorderError(code: String) {
                wisprStreamer?.close()
                handleVoiceOutcome(turn, voiceRouter.onError(turn, code))
            }

            override fun onPacketReady(packet: Packetizer.Packet) {
                // Packetizer streams directly to WisprStreamer inside VoiceController.
            }
        })
    }

    /** Explicit user-initiated fallback using Android's native SpeechRecognizer API. */
    private fun beginAndroidFallbackCapture() {
        voiceController?.stopListening()
        wisprStreamer?.close()
        ensureTts().stop()

        val micGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (!micGranted) {
            runCatching { Log.w(VOICE_LOG_TAG, "voice_error provider=android_speech code=RECORD_AUDIO_DENIED") }
            emitVoiceState("ERROR")
            emitVoiceError("RECORD_AUDIO_DENIED", VoiceTurnRouter.PROVIDER_ANDROID_SPEECH)
            bringAppForward()
            return
        }

        val turn = voiceRouter.beginListening(VoiceTurnRouter.PROVIDER_ANDROID_SPEECH)
        val langTag = GuidedStrings.localeFor(activeLanguage).toLanguageTag()
        runCatching { Log.i(VOICE_LOG_TAG, "voice_start provider=android_speech lang=$activeLanguage") }
        emitVoiceState("LISTENING")
        updateBubbleState(MicBubbleView.BubbleState.LISTENING)

        fallbackRecognizer.startAndroidSpeechFallback(
            context = this,
            languageTag = langTag,
            onResult = { transcript ->
                handleVoiceOutcome(turn, voiceRouter.onTranscript(turn, transcript, activeLanguage))
            },
            onError = { code ->
                handleVoiceOutcome(turn, voiceRouter.onError(turn, code))
            },
        )
    }

    private fun stopVoiceCapture() {
        voiceRouter.cancelVoice()
        voiceController?.stopListening()
        wisprStreamer?.close()
        fallbackRecognizer.cancelAndroidSpeech()
        emitVoiceState("IDLE")
        updateBubbleState(MicBubbleView.BubbleState.IDLE)
    }

    private fun handleVoiceOutcome(turn: Int, outcome: VoiceTurnRouter.Outcome) {
        mainHandler.post {
            when (outcome) {
                is VoiceTurnRouter.Outcome.IgnoredStaleTurn -> Unit
                is VoiceTurnRouter.Outcome.Command -> {
                    if (outcome.provider == VoiceTurnRouter.PROVIDER_WISPR) {
                        fallbackRecognizer.recordWisprSuccess()
                    }
                    runCatching {
                        Log.i(VOICE_LOG_TAG, "voice_command provider=${outcome.provider} cmd=${outcome.command.name}")
                    }
                    updateBubbleState(MicBubbleView.BubbleState.IDLE)
                    emitVoiceState("IDLE")
                    when (outcome.command) {
                        ControlGrammar.Command.STOP, ControlGrammar.Command.DONE -> {
                            SaarthiAccessibilityService.instance?.stopGuidance()
                            ttsSpeaker?.stop()
                        }
                        ControlGrammar.Command.REPEAT -> {
                            SaarthiAccessibilityService.instance?.repeatCurrentStep()
                                ?: ttsSpeaker?.repeat()
                        }
                        ControlGrammar.Command.SLOWER -> {
                            SaarthiAccessibilityService.instance?.slowerSpeech()
                                ?: ttsSpeaker?.slower()
                        }
                        ControlGrammar.Command.BACK -> {
                            SaarthiAccessibilityService.instance?.goBackStep()
                        }
                        ControlGrammar.Command.YES -> {
                            voiceCoordinator.onLocalYes()
                            SaarthiAccessibilityService.instance?.confirmLocalYes()
                        }
                        ControlGrammar.Command.HELP -> {
                            val text = GuidedStrings.circleAsk(activeLanguage)
                            if (lastTriggerFromBubble || voiceEventListener == null) {
                                ensureTts().speak(text, GuidedStrings.localeFor(activeLanguage))
                            }
                        }
                        else -> Unit
                    }
                }
                is VoiceTurnRouter.Outcome.Utterance -> {
                    if (outcome.provider == VoiceTurnRouter.PROVIDER_WISPR) {
                        fallbackRecognizer.recordWisprSuccess()
                    }
                    runCatching {
                        Log.i(
                            VOICE_LOG_TAG,
                            "voice_transcript provider=${outcome.provider} lang=${outcome.language ?: activeLanguage}",
                        )
                    }
                    updateBubbleState(MicBubbleView.BubbleState.IDLE)
                    emitVoiceState("IDLE")
                    if (voiceEventListener != null) {
                        emitVoiceTranscript(outcome.text, outcome.language, outcome.provider)
                    } else {
                        // Offline native fallback (using transcript already produced by Wispr Flow or opted-in Android speech)
                        val recipe = AssetTaskRepository.load(this).matchByUtterance(outcome.text)
                        if (recipe != null) {
                            SaarthiAccessibilityService.instance?.startGuidance(
                                stepsJson = recipe.stepsAsJson(),
                                language = activeLanguage,
                                completionText = GuidedStrings.defaultDone(activeLanguage),
                            )
                        } else {
                            ensureTts().speak(
                                GuidedStrings.didntCatch(activeLanguage),
                                GuidedStrings.localeFor(activeLanguage),
                            )
                        }
                    }
                }
                is VoiceTurnRouter.Outcome.Error -> {
                    if (!voiceCoordinator.isCurrentTurn(turn) && voiceRouter.activeTurn != turn) return@post
                    voiceController?.stopListening()
                    wisprStreamer?.close()
                    fallbackRecognizer.cancelAndroidSpeech()
                    updateBubbleState(MicBubbleView.BubbleState.IDLE)
                    val emittedCode = if (outcome.provider == VoiceTurnRouter.PROVIDER_WISPR &&
                        outcome.code in WISPR_ERROR_CODES
                    ) {
                        val nextTier = fallbackRecognizer.recordWisprFailure()
                        if (nextTier == FallbackRecognizer.Tier.TYPED_INPUT) "WISPR_UNAVAILABLE" else outcome.code
                    } else {
                        outcome.code
                    }
                    runCatching {
                        Log.w(VOICE_LOG_TAG, "voice_error provider=${outcome.provider} code=$emittedCode")
                    }
                    emitVoiceState("ERROR")
                    emitVoiceError(emittedCode, outcome.provider)
                    if (lastTriggerFromBubble || voiceEventListener == null) {
                        val spokenErr = when {
                            emittedCode == "RECORD_AUDIO_DENIED" -> GuidedStrings.micOff(activeLanguage)
                            outcome.provider == VoiceTurnRouter.PROVIDER_ANDROID_SPEECH ->
                                GuidedStrings.androidSpeechUnavailable(activeLanguage)
                            emittedCode in setOf("NO_SPEECH", "EMPTY_TRANSCRIPT", "ACCIDENTAL_TAP") ->
                                GuidedStrings.didntCatch(activeLanguage)
                            else -> GuidedStrings.wisprUnavailable(activeLanguage)
                        }
                        ensureTts().speak(spokenErr, GuidedStrings.localeFor(activeLanguage))
                    }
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

    private fun emitVoiceTranscript(text: String, language: String?, provider: String) {
        mainHandler.post { voiceEventListener?.onVoiceTranscript(text, language, provider) }
    }

    private fun emitVoiceError(code: String, provider: String) {
        mainHandler.post { voiceEventListener?.onVoiceError(code, provider) }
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
        fallbackRecognizer.cancelAndroidSpeech()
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
