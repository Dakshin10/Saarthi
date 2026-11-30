package ai.saarthi.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import ai.saarthi.MainActivity
import ai.saarthi.accessibility.SaarthiAccessibilityService
import ai.saarthi.voice.TtsSpeaker
import ai.saarthi.voice.VoiceController
import org.json.JSONArray

/**
 * FloatingOverlayService — keeps the floating Saarthi orb + step card visible
 * when the user leaves the app to navigate Launcher / WhatsApp / Settings.
 */
class FloatingOverlayService : Service() {

    companion object {
        private const val CHANNEL_ID = "saarthi_floating_guide"
        private const val NOTIF_ID = 101

        @Volatile
        var isGuidanceActive: Boolean = false

        const val ACTION_SHOW_BUBBLE = "ai.saarthi.ACTION_SHOW_BUBBLE"
        const val ACTION_START_GUIDANCE = "ai.saarthi.ACTION_START_GUIDANCE"
        const val ACTION_SYNC_GUIDANCE_NOTIFICATION = "ai.saarthi.ACTION_SYNC_GUIDANCE_NOTIFICATION"
        const val ACTION_STOP_GUIDANCE = "ai.saarthi.ACTION_STOP_GUIDANCE"
        const val EXTRA_STEPS_JSON = "steps_json"
        const val EXTRA_LANGUAGE = "language"
        const val EXTRA_COMPLETION_TEXT = "completion_text"
        const val EXTRA_BACKEND_URL = "backend_url"
        const val EXTRA_SESSION_ID = "session_id"
        const val EXTRA_DEVICE_JWT = "device_jwt"
        const val EXTRA_EVENT_SEQ = "event_seq"
        const val EXTRA_TARGET_PACKAGE = "target_package"
        const val EXTRA_LAUNCH_TARGET = "launch_target"
        const val EXTRA_LIVE_AGENT_MODE = "live_agent_mode"
        const val EXTRA_GOAL_POST_JSON = "goal_post_json"
        const val EXTRA_APP_VERSION_RANGE_JSON = "app_version_range_json"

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
            targetPackage: String? = null,
            launchTargetOnStart: Boolean = false,
            liveAgentMode: Boolean = false,
            goalPostJson: String? = null,
            appVersionRangeJson: String? = null,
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
                putExtra(EXTRA_TARGET_PACKAGE, targetPackage)
                putExtra(EXTRA_LAUNCH_TARGET, launchTargetOnStart)
                putExtra(EXTRA_LIVE_AGENT_MODE, liveAgentMode)
                putExtra(EXTRA_GOAL_POST_JSON, goalPostJson)
                putExtra(EXTRA_APP_VERSION_RANGE_JSON, appVersionRangeJson)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun syncGuidanceNotification(context: Context) {
            isGuidanceActive = true
            val intent = Intent(context, FloatingOverlayService::class.java).apply {
                action = ACTION_SYNC_GUIDANCE_NOTIFICATION
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            isGuidanceActive = false
            context.stopService(Intent(context, FloatingOverlayService::class.java))
        }
    }

    private data class FallbackStep(val caption: String, val speechText: String)

    private var fallbackOverlay: OverlayManager? = null
    private var ttsSpeaker: TtsSpeaker? = null
    private var steps: List<FallbackStep> = emptyList()
    private var activeLanguage: String = "en"
    private var completionText: String = ""
    private var currentIndex = 0
    private var cardVisible = true

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val chan = NotificationChannel(
                CHANNEL_ID,
                "Saarthi Floating Guide",
                NotificationManager.IMPORTANCE_LOW,
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(chan)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIF_ID, buildNotification())
        when (intent?.action) {
            ACTION_SYNC_GUIDANCE_NOTIFICATION -> {
                isGuidanceActive = true
            }
            ACTION_STOP_GUIDANCE -> {
                isGuidanceActive = false
                SaarthiAccessibilityService.instance?.stopGuidance()
                ttsSpeaker?.stop()
                fallbackOverlay?.hideAll()
                stopSelf()
            }
            ACTION_START_GUIDANCE -> {
                isGuidanceActive = true
                val stepsJson = intent.getStringExtra(EXTRA_STEPS_JSON) ?: "[]"
                activeLanguage = GuidedStrings.normalizeLang(intent.getStringExtra(EXTRA_LANGUAGE))
                completionText = intent.getStringExtra(EXTRA_COMPLETION_TEXT)
                    ?.takeIf { it.isNotBlank() }
                    ?: GuidedStrings.defaultDone(activeLanguage)
                val backendUrl = intent.getStringExtra(EXTRA_BACKEND_URL)
                val sessionId = intent.getStringExtra(EXTRA_SESSION_ID)
                val deviceJwt = intent.getStringExtra(EXTRA_DEVICE_JWT)
                val eventSeq = intent.getIntExtra(EXTRA_EVENT_SEQ, 0)
                val targetPackage = intent.getStringExtra(EXTRA_TARGET_PACKAGE)
                val launchTargetOnStart = intent.getBooleanExtra(EXTRA_LAUNCH_TARGET, false)
                val liveAgentMode = intent.getBooleanExtra(EXTRA_LIVE_AGENT_MODE, false)
                val goalPostJson = intent.getStringExtra(EXTRA_GOAL_POST_JSON)
                val appVersionRangeJson = intent.getStringExtra(EXTRA_APP_VERSION_RANGE_JSON)

                steps = parseSteps(stepsJson)
                currentIndex = if (launchTargetOnStart && !targetPackage.isNullOrBlank() &&
                    steps.size > 1 && firstStepExpectsPackage(stepsJson, targetPackage)
                ) {
                    1
                } else {
                    0
                }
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
                        targetPackage = targetPackage,
                        launchTargetOnStart = launchTargetOnStart,
                        liveAgentMode = liveAgentMode,
                        goalPostJson = goalPostJson,
                        appVersionRangeJson = appVersionRangeJson,
                    )
                } else if (Settings.canDrawOverlays(this)) {
                    ensureTts()
                    renderFallbackStep()
                }
            }
            ACTION_SHOW_BUBBLE -> {
                val a11y = SaarthiAccessibilityService.instance
                if (isGuidanceActive || a11y?.isSessionActive == true) {
                    return START_STICKY
                }
                if (a11y != null) {
                    fallbackOverlay?.hideAll()
                    a11y.showBubbleOnly()
                } else if (Settings.canDrawOverlays(this)) {
                    ensureFallbackOverlay().showFloatingBubble(onTap = { bringAppForward() })
                }
            }
        }
        return START_STICKY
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

    private fun firstStepExpectsPackage(stepsJson: String, targetPackage: String): Boolean = runCatching {
        val arr = JSONArray(stepsJson)
        if (arr.length() == 0) return@runCatching false
        val exp = arr.getJSONObject(0).optString("expectedPackage", "")
        exp.isNotEmpty() && ai.saarthi.resolve.PostconditionEvaluator.matchesPackage(targetPackage, exp)
    }.getOrDefault(false)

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
        val hintNotice = when (activeLanguage) {
            "ta" -> "பெட்டி தெரிய Accessibility-ஐ இயக்கவும்"
            "hi" -> "बॉक्स दिखाने के लिए Accessibility चालू करें"
            else -> "Turn on Accessibility to show highlight boxes"
        }
        ensureTts().speak(step.speechText, GuidedStrings.localeFor(activeLanguage))
        ensureFallbackOverlay().showStep(
            stepIndex = idx + 1,
            stepTotal = steps.size,
            captionText = step.caption,
            targetBoundsPx = null,
            language = activeLanguage,
            noticeText = hintNotice,
            onRepeat = { ensureTts().speak(step.speechText, GuidedStrings.localeFor(activeLanguage)) },
            onBack = {
                if (currentIndex > 0) {
                    currentIndex--
                    renderFallbackStep()
                }
            },
            onNext = {
                if (currentIndex < steps.lastIndex) {
                    currentIndex++
                    renderFallbackStep()
                } else {
                    isGuidanceActive = false
                    ttsSpeaker?.stop()
                    fallbackOverlay?.stopGuidanceAndRestoreBubble { bringAppForward() }
                }
            },
            onStop = {
                isGuidanceActive = false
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
        isGuidanceActive = false
        SaarthiAccessibilityService.instance?.stopGuidance()
        fallbackOverlay?.hideAll()
        ttsSpeaker?.shutdown()
        ttsSpeaker = null
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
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
