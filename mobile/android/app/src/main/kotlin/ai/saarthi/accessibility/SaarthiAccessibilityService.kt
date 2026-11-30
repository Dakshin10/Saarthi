package ai.saarthi.accessibility

import ai.saarthi.MainActivity
import ai.saarthi.ai.ModelRouter
import ai.saarthi.ai.PerceptionStrategy
import ai.saarthi.circle.CircleSession
import ai.saarthi.net.BackendClient
import ai.saarthi.net.BackendConfig
import ai.saarthi.net.NavGraphCache
import ai.saarthi.net.SessionStreamClient
import ai.saarthi.net.TokenStore
import ai.saarthi.net.model.DirectiveDto
import ai.saarthi.net.model.NavGraphSubsetDto
import ai.saarthi.net.model.StreamMessageDto
import ai.saarthi.net.model.TargetSpecDto
import ai.saarthi.overlay.AssistantUiState
import ai.saarthi.overlay.FloatingOverlayService
import ai.saarthi.overlay.GuidedStrings
import ai.saarthi.overlay.MicBubbleView
import ai.saarthi.overlay.OverlayManager
import ai.saarthi.resolve.AppLaunchHelper
import ai.saarthi.resolve.GuidanceStepNavigator
import ai.saarthi.resolve.PlanAheadExecutor
import ai.saarthi.resolve.PostconditionEvaluator
import ai.saarthi.resolve.RecipeAdapter
import ai.saarthi.resolve.StepEngine
import ai.saarthi.resolve.StepResolver
import ai.saarthi.safety.SafetyConfigCache
import ai.saarthi.safety.SafetyGuard
import ai.saarthi.safety.ScamGuard
import ai.saarthi.safety.SensitiveScreenDetector
import ai.saarthi.screen.RedactedSnapshot
import ai.saarthi.screen.Redactor
import ai.saarthi.screen.ScreenNormalizer
import ai.saarthi.screen.VisionFallbackHelper
import ai.saarthi.session.SessionCoordinator
import ai.saarthi.voice.TtsSpeaker
import ai.saarthi.voice.VoiceController
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

typealias GuidedStepSpec = GuidanceStepNavigator.StepSpec

/**
 * SaarthiAccessibilityService — live screen understanding + two-window Guided Mode overlay.
 *
 * - Scans topmost application/popup windows (C9) so overflow menus and dialogs are always seen.
 * - Draws highlight box + dark-outlined golden arrow + top instruction banner via TYPE_ACCESSIBILITY_OVERLAY.
 * - Speaks each step once in en-IN / ta-IN / hi-IN via TtsSpeaker (never talking over VoiceController).
 * - Debounces scroll/content/window updates at 150 ms, shows off-screen scroll arrows, handles wrong taps
 *   gently without error sounds, hits backend recover.py fallback after 3 s missing target, escalates pulse
 *   + repeats voice once after 15 s idle, honors SENSITIVE_HOLD, and auto-dismisses completion after 4 s.
 */
class SaarthiAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: SaarthiAccessibilityService? = null
            private set

        private const val DEBOUNCE_REANCHOR_MS = 35L
        private const val TRAILING_REANCHOR_MS = 50L
        private const val SUCCESS_TICK_MS = 130L
        private const val AUTO_LAUNCH_GRACE_MS = 650L
        private const val MISSING_TARGET_RECOVERY_MS = 1200L
        private const val IDLE_ESCALATION_MS = 15_000L
        private const val COMPLETION_DISMISS_MS = 4000L
        const val MAX_SCAN_NODES = 600

        /**
         * Text fallback order: text -> contentDescription -> hintText (API 26+).
         * Ensures empty input fields labelled only by their hint (e.g. "Where to?") are visible.
         */
        fun resolveDisplayText(text: String?, hintText: String?): String? {
            val cleanText = text?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanText != null) return cleanText
            return hintText?.trim()?.takeIf { it.isNotEmpty() }
        }

        fun computeInitialStepIndex(
            steps: List<GuidedStepSpec>,
            targetPackage: String?,
            launchTargetOnStart: Boolean,
        ): Int {
            if (!launchTargetOnStart || targetPackage.isNullOrBlank() || steps.size <= 1) return 0
            val firstExpPkg = steps.firstOrNull()?.expectedPackage ?: return 0
            return if (PostconditionEvaluator.matchesPackage(targetPackage, firstExpPkg)) 1 else 0
        }

        /** Resolves an element ID such as "e12" against captured screen bounding boxes. */
        fun resolveTargetRectForDirective(
            targetId: String?,
            bounds: List<RectF>?,
        ): RectF? {
            if (targetId.isNullOrBlank() || bounds.isNullOrEmpty()) return null
            val idx = targetId.removePrefix("e").toIntOrNull() ?: return null
            return bounds.getOrNull(idx)
        }
    }

    private lateinit var overlayManager: OverlayManager
    private lateinit var ttsSpeaker: TtsSpeaker
    private val coordinator = SessionCoordinator()
    private val debouncer = EventDebouncer(windowDebounceMs = 0L, contentDebounceMs = DEBOUNCE_REANCHOR_MS)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val isSessionActive: Boolean
        get() = sessionActive

    private var sessionActive = false
    private var preparingActive = false
    private var liveAgentMode = false
    private var cardVisible = true
    private var isTransitioningStep = false
    private var lastLiveScreenSigSent: String? = null
    private var lastLiveSpokenKey: String? = null
    private val latestPxBoundsBySnapshot = LinkedHashMap<String, List<RectF>>()
    private var primaryLastPxBounds: List<RectF> = emptyList()
    private var steps: List<GuidedStepSpec> = emptyList()
    private var stepEngine: StepEngine<GuidedStepSpec> = StepEngine(emptyList())
    private var currentStep = 0
    private var language = "en"
    private var completionText = ""
    private var lastMatchedBounds: RectF? = null
    private var recentMatchedBounds: RectF? = null
    private var recentMatchedBoundsAtMs: Long = 0L
    private var recentMatchedBoundsStep: Int = -1
    private var lastWindowClass: String? = null
    private var lastObservedPackage: String? = null
    private var autoLaunchPackage: String? = null
    private var autoLaunchGraceUntilMs: Long = 0L
    private var lastStepAdvanceMs: Long = 0L
    private var lastUserClickAdvanceMs: Long = 0L
    private var lastWrongTapMs: Long = 0L
    private var lastSpokenStepIndex: Int = -1
    private var lastScrollNoticeDir = OverlayManager.OffScreenDirection.NONE
    private var lastHoldSpoken = false
    private var recoveryNotice: String? = null
    private var expectedTaskPackage: String? = null
    private var recoveryBoundsPx: RectF? = null
    private var recoveryCallout: String? = null
    private var recoveryActionChips: List<String> = emptyList()
    private var recoveryChipHandler: ((String) -> Unit)? = null
    private var latestFastSnapCache: RedactedSnapshot? = null
    private var latestRedactedSnapshot: RedactedSnapshot? = null
    private var missingTargetStepIndex: Int = -1
    private var recoveryTriggeredForStep: Int = -1
    private var lastRecoverySpokenSig: String? = null
    private var trailingToken: Long = 0L
    private var cachedSafeTopPx: Float = -1f
    private var cachedNavHeightPx: Float = -1f

    private var backendClient: BackendClient? = null
    private var backendDeviceJwt: String? = null
    private var streamClient: SessionStreamClient? = null
    private var planAheadExecutor: PlanAheadExecutor? = null
    private var backendSessionId: String? = null
    private var backendEventSeq: Int = 0
    private var recoveryJob: Job? = null
    private var redactionJob: Job? = null
    private var navGraphJob: Job? = null
    private val navGraphCache = NavGraphCache()
    /** Cached nav graph for the target app; null until fetched (guidance works without it). */
    private var navGraph: NavGraphSubsetDto? = null
    /** Raw v2 plan goal_post JSON. Completion is verified against it from Phase 5 onward. */
    private var goalPostJson: String? = null
    private val circleSession by lazy { CircleSession(cacheDirProvider = { cacheDir }) }

    @Volatile
    var visualFallbackEnabled: Boolean = false
    private var visionCaptureAttemptedForSig: String? = null

    @Volatile
    private var debugEventObserver: ((AccessibilityEvent) -> Unit)? = null

    fun setDebugEventObserver(observer: ((AccessibilityEvent) -> Unit)?) {
        if ((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            debugEventObserver = observer
        }
    }

    private val delayedRefreshRunnable = Runnable {
        if (sessionActive && !isTransitioningStep) {
            updateOverlayFromLiveTree(allowSkipAhead = true)
        }
    }

    private val debouncedReanchorRunnable = Runnable {
        if (sessionActive && !isTransitioningStep && debouncer.shouldExecuteTrailing(trailingToken)) {
            updateOverlayFromLiveTree(allowSkipAhead = true)
        }
    }

    private val missingTargetRunnable = Runnable {
        triggerTargetMissingRecovery()
    }

    private val idle15sRunnable = Runnable {
        triggerIdleEscalation()
    }

    private val completionDismissRunnable = Runnable {
        if (sessionActive) stopGuidance()
    }

    private val autoLaunchGraceRunnable = Runnable {
        if (sessionActive && !isTransitioningStep) {
            autoLaunchPackage = null
            autoLaunchGraceUntilMs = 0L
            updateOverlayFromLiveTree(allowSkipAhead = true)
        }
    }

    private val finishTransitionRunnable = Runnable {
        if (sessionActive && isTransitioningStep) {
            completeAdvanceAfterTick()
        }
    }

    override fun onServiceConnected() {
        instance = this
        overlayManager = OverlayManager(this)
        SafetyConfigCache.loadFromPrefs(this)
        refreshCachedInsets()
        ensureTtsInitialized()
        val info = serviceInfo ?: AccessibilityServiceInfo()
        info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
            AccessibilityEvent.TYPE_WINDOWS_CHANGED or
            AccessibilityEvent.TYPE_VIEW_SCROLLED or
            AccessibilityEvent.TYPE_VIEW_CLICKED
        info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
        info.flags = AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS or
            AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
            AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
            AccessibilityServiceInfo.FLAG_REQUEST_ENHANCED_WEB_ACCESSIBILITY
        info.notificationTimeout = 16
        serviceInfo = info
    }

    private fun refreshCachedInsets() {
        val dm = resources.displayMetrics
        cachedSafeTopPx = resources.getIdentifier("status_bar_height", "dimen", "android").let { resId ->
            if (resId > 0) resources.getDimensionPixelSize(resId).toFloat() else 24f * dm.density
        }
        cachedNavHeightPx = resources.getIdentifier("navigation_bar_height", "dimen", "android").let { resId ->
            if (resId > 0) resources.getDimensionPixelSize(resId).toFloat() else 0f
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshCachedInsets()
        if (!::overlayManager.isInitialized) return
        if (sessionActive && steps.isNotEmpty() && !isTransitioningStep) {
            mainHandler.post { updateOverlayFromLiveTree(allowSkipAhead = false) }
        } else if (!sessionActive) {
            // Re-anchor bubble within rotated bounds if shown
            overlayManager.hideFloatingBubble()
            showBubbleOnly()
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        teardownCompletely()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        teardownCompletely()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun teardownCompletely() {
        instance = null
        sessionActive = false
        steps = emptyList()
        cancelAllGuidedTimers()
        if (::ttsSpeaker.isInitialized) ttsSpeaker.shutdown()
        if (::overlayManager.isInitialized) overlayManager.hideAll()
    }

    private fun ensureTtsInitialized() {
        if (!::ttsSpeaker.isInitialized) {
            ttsSpeaker = TtsSpeaker(this) { VoiceController.isAnyListening }.apply {
                onSpeakingStateChanged = { speaking ->
                    if (::overlayManager.isInitialized) {
                        overlayManager.setUiState(
                            when {
                                speaking -> AssistantUiState.SPEAKING
                                sessionActive -> AssistantUiState.GUIDING
                                else -> AssistantUiState.COLLAPSED
                            },
                        )
                    }
                }
                init()
            }
        }
    }

    private fun launchMainScreen() {
        val launch = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(launch)
    }

    fun showBubbleOnly() {
        if (sessionActive || preparingActive) return
        if (!::overlayManager.isInitialized) overlayManager = OverlayManager(this)
        overlayManager.showFloatingBubble(
            onTap = {
                if (sessionActive && steps.isNotEmpty()) {
                    cardVisible = !cardVisible
                    if (cardVisible) updateOverlayFromLiveTree(allowSkipAhead = false) else overlayManager.hideStepCard()
                } else {
                    launchMainScreen()
                }
            },
            state = MicBubbleView.BubbleState.IDLE,
            onLongPress = {
                startCircleToAsk(language)
            },
        )
    }

    fun setVoiceUiState(state: AssistantUiState) {
        if (!::overlayManager.isInitialized) overlayManager = OverlayManager(this)
        if (state == AssistantUiState.LISTENING && ::ttsSpeaker.isInitialized) {
            ttsSpeaker.stop()
        }
        overlayManager.setUiState(state)
    }

    fun pushVoiceRms(level: Float) {
        if (!::overlayManager.isInitialized) return
        overlayManager.setRmsLevel(level)
    }

    fun showPreparingBanner(caption: String, lang: String = this.language) {
        if (sessionActive) {
            cancelAllGuidedTimers()
            if (::ttsSpeaker.isInitialized) ttsSpeaker.stop()
            streamClient?.close()
            streamClient = null
            planAheadExecutor = null
            sessionActive = false
            FloatingOverlayService.isGuidanceActive = false
            clearRecoveryState()
            overlayManager.clearHighlightInstant()
        }
        if (!::overlayManager.isInitialized) overlayManager = OverlayManager(this)
        this.language = GuidedStrings.normalizeLang(lang)
        preparingActive = true
        overlayManager.showStep(
            stepIndex = 1,
            stepTotal = 1,
            captionText = caption,
            targetBoundsPx = null,
            targetCalloutText = caption,
            language = this.language,
            isHold = false,
            onRepeat = {},
            onBack = {},
            onStop = {
                preparingActive = false
                overlayManager.stopGuidanceAndRestoreBubble { launchMainScreen() }
            },
        )
    }

    private fun showImmediateStepCard(idx: Int) {
        if (!cardVisible || steps.isEmpty()) return
        val spec = steps[idx.coerceIn(0, steps.lastIndex)]
        overlayManager.showStep(
            stepIndex = idx + 1,
            stepTotal = steps.size,
            captionText = spec.caption,
            targetBoundsPx = null,
            targetCalloutText = spec.caption,
            language = language,
            noticeText = recoveryNotice,
            isHold = false,
            onRepeat = { speakInLanguage(spec.speechText) },
            onBack = { goBackOneStep() },
            onNext = { advanceStepManually() },
            onStop = { stopGuidance() },
            targetRegionHint = spec.regionHint,
        )
    }

    fun startGuidance(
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
    ) {
        if (!::overlayManager.isInitialized) overlayManager = OverlayManager(this)
        cancelAllGuidedTimers()
        preparingActive = false
        this.liveAgentMode = liveAgentMode
        lastLiveScreenSigSent = null
        lastLiveSpokenKey = null
        latestPxBoundsBySnapshot.clear()
        primaryLastPxBounds = emptyList()

        this.language = GuidedStrings.normalizeLang(language)
        this.completionText = completionText.ifBlank { GuidedStrings.defaultDone(this.language) }
        steps = RecipeAdapter.parseNavigatorSteps(stepsJson, this.language, targetPackage?.takeIf { it.isNotBlank() })
        this.goalPostJson = goalPostJson?.takeIf { it.isNotBlank() }
        if (steps.isEmpty()) {
            FloatingOverlayService.isGuidanceActive = false
            sessionActive = false
            return
        }

        val hasTargetLaunch = launchTargetOnStart && !targetPackage.isNullOrBlank()
        val initialIdx = computeInitialStepIndex(steps, targetPackage, launchTargetOnStart)

        stepEngine = StepEngine(steps)
        stepEngine.jumpToIndex(initialIdx)
        currentStep = initialIdx
        lastMatchedBounds = null
        recentMatchedBounds = null
        recentMatchedBoundsAtMs = 0L
        recentMatchedBoundsStep = -1
        lastWindowClass = null
        lastObservedPackage = null
        lastStepAdvanceMs = 0L
        lastUserClickAdvanceMs = 0L
        lastWrongTapMs = 0L
        lastSpokenStepIndex = initialIdx
        lastScrollNoticeDir = OverlayManager.OffScreenDirection.NONE
        lastHoldSpoken = false
        clearRecoveryState()
        expectedTaskPackage = targetPackage?.takeIf { it.isNotBlank() }
            ?: steps.firstNotNullOfOrNull { it.expectedPackage }
        latestFastSnapCache = null
        latestRedactedSnapshot = null
        missingTargetStepIndex = -1
        recoveryTriggeredForStep = -1
        lastRecoverySpokenSig = null
        isTransitioningStep = false

        if (hasTargetLaunch) {
            autoLaunchPackage = targetPackage
            autoLaunchGraceUntilMs = System.currentTimeMillis() + AUTO_LAUNCH_GRACE_MS
        } else {
            autoLaunchPackage = null
            autoLaunchGraceUntilMs = 0L
        }

        FloatingOverlayService.isGuidanceActive = true
        sessionActive = true
        cardVisible = true
        debouncer.reset()
        coordinator.nextTurn()
        coordinator.startGuidedFlow(steps.size)
        coordinator.jumpToGuidedStep(initialIdx)

        // Show the bottom bar synchronously BEFORE TTS init, WebSocket connect, or tree scan.
        showImmediateStepCard(initialIdx)

        ensureTtsInitialized()
        speakInLanguage(steps[initialIdx].speechText)

        val effectiveBackendUrl = backendUrl?.takeIf { it.isNotBlank() } ?: BackendConfig.baseUrl
        if (!effectiveBackendUrl.isNullOrBlank()) {
            BackendConfig.set(effectiveBackendUrl)
        }
        backendDeviceJwt = deviceJwt
        if (!effectiveBackendUrl.isNullOrBlank() && !sessionId.isNullOrBlank() && !deviceJwt.isNullOrBlank()) {
            backendClient = BackendClient(effectiveBackendUrl, TokenStore()).apply { setDeviceJwt(deviceJwt) }
            backendSessionId = sessionId
            backendEventSeq = eventSeq
            streamClient?.close()
            streamClient = SessionStreamClient(
                baseUrl = effectiveBackendUrl,
                sessionId = sessionId,
                jwtProvider = { deviceJwt },
                onMessage = { msg -> handleStreamMessage(msg) },
                initialSeq = eventSeq,
            ).also { it.connect(resume = false) }
            planAheadExecutor = if (!liveAgentMode) {
                PlanAheadExecutor(
                    onBackgroundReportScreen = { snap, stepId ->
                        streamClient?.sendScreenUpdate(snap, stepId)
                    },
                    onBackgroundReportTap = { stepId, elId, snap ->
                        streamClient?.sendTapObserved(stepId, elId, snap.signature)
                    },
                    onServerIntervention = { dir ->
                        mainHandler.post { applyServerDirective(dir) }
                    },
                ).apply {
                    loadPlan(
                        steps.mapIndexed { idx, s ->
                            PlanAheadExecutor.PlanStep(
                                stepId = s.stepId ?: "step_${idx + 1}",
                                targetSpec = TargetSpecDto(
                                    labels = s.labels,
                                    viewIdHints = s.viewIdHints,
                                    roles = s.roles,
                                    regionHint = s.regionHint,
                                ),
                                defaultSpeech = s.speechText,
                                defaultCaption = s.caption,
                                expectedPackage = s.expectedPackage,
                            )
                        }
                    )
                }
            } else {
                null
            }
            prefetchNavGraph(sessionId)
        } else {
            backendClient = null
            streamClient?.close()
            streamClient = null
            planAheadExecutor = null
            backendSessionId = null
            backendEventSeq = 0
        }

        updateOverlayFromLiveTree(allowSkipAhead = true)
        scheduleFollowUpScans()
        if (autoLaunchPackage != null) {
            mainHandler.postDelayed(autoLaunchGraceRunnable, AUTO_LAUNCH_GRACE_MS + 30L)
        }
    }

    private fun clearRecoveryState() {
        recoveryNotice = null
        recoveryBoundsPx = null
        recoveryCallout = null
        recoveryActionChips = emptyList()
        recoveryChipHandler = null
        lastRecoverySpokenSig = null
    }

    private fun appLabelForPackage(pkg: String): String {
        val labelFromPm = runCatching {
            val appInfo = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(appInfo).toString().trim()
        }.getOrNull()
        if (!labelFromPm.isNullOrBlank()) return labelFromPm
        val generic = setOf("com", "org", "net", "in", "io", "ai", "android", "app", "apps")
        val part = pkg.split('.').lastOrNull { it.isNotBlank() && it.lowercase() !in generic }
            ?: pkg.substringAfterLast('.')
        return part.replaceFirstChar { it.uppercase() }
    }

    private fun jumpToStep(index: Int) {
        if (steps.isEmpty()) return
        val clamped = index.coerceIn(0, steps.lastIndex)
        currentStep = clamped
        stepEngine.jumpToIndex(clamped)
        coordinator.jumpToGuidedStep(clamped)
        lastSpokenStepIndex = -1
        lastMatchedBounds = null
        recentMatchedBounds = null
        recentMatchedBoundsAtMs = 0L
        recentMatchedBoundsStep = -1
        clearRecoveryState()
        lastScrollNoticeDir = OverlayManager.OffScreenDirection.NONE
        missingTargetStepIndex = -1
        recoveryTriggeredForStep = -1
        cancelStepTimers()
    }

    private fun prefetchNavGraph(sessionId: String) {
        val pkg = expectedTaskPackage ?: return
        navGraph = navGraphCache.get(pkg)
        if (navGraph != null) return
        val client = backendClient ?: return
        navGraphJob?.cancel()
        navGraphJob = serviceScope.launch {
            val fetched = runCatching { client.fetchNavGraphSubset(sessionId, pkg) }.getOrNull() ?: return@launch
            navGraphCache.put(pkg, fetched)
            if (sessionActive && expectedTaskPackage == pkg) navGraph = fetched
        }
    }

    fun stopGuidance() {
        FloatingOverlayService.isGuidanceActive = false
        coordinator.nextTurn()
        circleSession.clear()
        preparingActive = false
        liveAgentMode = false
        sessionActive = false
        lastLiveScreenSigSent = null
        lastLiveSpokenKey = null
        latestPxBoundsBySnapshot.clear()
        primaryLastPxBounds = emptyList()
        isTransitioningStep = false
        navGraphJob?.cancel()
        navGraphJob = null
        navGraph = null
        goalPostJson = null
        steps = emptyList()
        lastMatchedBounds = null
        recentMatchedBounds = null
        recentMatchedBoundsAtMs = 0L
        recentMatchedBoundsStep = -1
        autoLaunchPackage = null
        autoLaunchGraceUntilMs = 0L
        lastObservedPackage = null
        lastSpokenStepIndex = -1
        clearRecoveryState()
        expectedTaskPackage = null
        latestFastSnapCache = null
        visionCaptureAttemptedForSig = null
        streamClient?.close()
        streamClient = null
        planAheadExecutor = null
        coordinator.stopGuidedFlow()
        cancelAllGuidedTimers()
        if (::ttsSpeaker.isInitialized) ttsSpeaker.stop()
        if (::overlayManager.isInitialized) {
            overlayManager.stopGuidanceAndRestoreBubble { launchMainScreen() }
        }
    }

    private fun cancelStepTimers() {
        mainHandler.removeCallbacks(missingTargetRunnable)
        mainHandler.removeCallbacks(idle15sRunnable)
        recoveryJob?.cancel()
        recoveryJob = null
    }

    private fun cancelAllGuidedTimers() {
        mainHandler.removeCallbacks(delayedRefreshRunnable)
        mainHandler.removeCallbacks(debouncedReanchorRunnable)
        mainHandler.removeCallbacks(completionDismissRunnable)
        mainHandler.removeCallbacks(autoLaunchGraceRunnable)
        mainHandler.removeCallbacks(finishTransitionRunnable)
        redactionJob?.cancel()
        redactionJob = null
        cancelStepTimers()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event != null && (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            debugEventObserver?.invoke(event)
        }
        if (!sessionActive) return
        event ?: return
        val pkg = event.packageName?.toString().orEmpty()
        if (pkg == packageName || pkg == "ai.saarthi") return

        if (event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            handleViewClicked(event)
            return
        }

        val relevant = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED
        if (!relevant) return

        val isWin = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        val curWinClass = if (isWin) event.className?.toString() else null

        if (isWin && isTransitioningStep) {
            val prevPkg = lastObservedPackage ?: latestRedactedSnapshot?.packageName
            val pkgChanged = prevPkg != null && pkg.isNotEmpty() && prevPkg != pkg
            val winChanged = curWinClass != null && lastWindowClass != null && curWinClass != lastWindowClass
            if (pkgChanged || winChanged) {
                if (curWinClass != null) lastWindowClass = curWinClass
                mainHandler.removeCallbacks(finishTransitionRunnable)
                completeAdvanceAfterTick()
                return
            }
        }

        if (isWin && (lastMatchedBounds != null || recoveryBoundsPx != null) && !isTransitioningStep) {
            val prevPkg = lastObservedPackage ?: latestRedactedSnapshot?.packageName
            val pkgChanged = prevPkg != null && pkg.isNotEmpty() && prevPkg != pkg
            val winChanged = curWinClass != null && lastWindowClass != null && curWinClass != lastWindowClass
            if (pkgChanged || winChanged) {
                lastMatchedBounds?.let {
                    recentMatchedBounds = RectF(it)
                    recentMatchedBoundsAtMs = System.currentTimeMillis()
                    recentMatchedBoundsStep = currentStep
                }
                overlayManager.clearHighlightInstant()
                lastMatchedBounds = null
                recoveryBoundsPx = null
            }
            if (curWinClass != null) lastWindowClass = curWinClass
        }
        if (debouncer.shouldProcessFast(pkg, curWinClass, isWin)) {
            if (!isTransitioningStep) {
                updateOverlayFromLiveTree(allowSkipAhead = true)
            }
        }
        debouncer.scheduleTrailing(pkg, TRAILING_REANCHOR_MS)?.let { (token, delayMs) ->
            trailingToken = token
            mainHandler.removeCallbacks(debouncedReanchorRunnable)
            mainHandler.postDelayed(debouncedReanchorRunnable, delayMs)
        }
    }

    override fun onInterrupt() {
        if (::overlayManager.isInitialized) {
            sessionActive = false
            cancelAllGuidedTimers()
            if (::ttsSpeaker.isInitialized) ttsSpeaker.stop()
            overlayManager.hideAll()
        }
    }

    private fun handleViewClicked(event: AccessibilityEvent) {
        val now = System.currentTimeMillis()
        if (isTransitioningStep || steps.isEmpty()) return
        if (coordinator.currentState == SessionCoordinator.State.SENSITIVE_HOLD) return
        if (now - lastUserClickAdvanceMs < 180L) return

        val pkg = event.packageName?.toString().orEmpty()
        val clickedSource = event.source
        if (pkg == "com.android.systemui" || clickedSource?.window?.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
            return
        }

        val idx = currentStep.coerceIn(0, steps.lastIndex)
        val spec = steps[idx]

        val clickRect = Rect()
        clickedSource?.getBoundsInScreen(clickRect)

        val clickedTexts = mutableListOf<String>()
        val clickedViewIds = mutableListOf<String>()
        event.text.forEach { it?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() }?.let(clickedTexts::add) }
        event.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(clickedTexts::add)
        clickedSource?.let { collectSubtreeDetails(it, clickedTexts, clickedViewIds) }

        val activeBox = lastMatchedBounds?.let {
            GuidanceStepNavigator.RectBox(it.left, it.top, it.right, it.bottom)
        }
        val recentBox = if (recentMatchedBoundsStep == idx && now - recentMatchedBoundsAtMs <= 600L) {
            recentMatchedBounds?.let {
                GuidanceStepNavigator.RectBox(it.left, it.top, it.right, it.bottom)
            }
        } else {
            null
        }
        val clickBox = if (!clickRect.isEmpty) {
            GuidanceStepNavigator.RectBox(
                clickRect.left.toFloat(),
                clickRect.top.toFloat(),
                clickRect.right.toFloat(),
                clickRect.bottom.toFloat(),
            )
        } else {
            null
        }

        val matched = GuidanceStepNavigator.matchesClick(
            step = spec,
            click = GuidanceStepNavigator.ClickInput(
                clickedTexts = clickedTexts,
                clickedViewIds = clickedViewIds,
                clickBounds = clickBox,
                density = resources.displayMetrics.density,
            ),
            activeTargetBounds = activeBox,
            recentTargetBounds = recentBox,
        )

        if (matched) {
            lastUserClickAdvanceMs = now
            onTargetTappedSuccess()
            return
        }

        // If the user tapped the highlighted recovery target (Back / Dismiss), don't flag as wrongTap
        val recBox = recoveryBoundsPx?.let {
            val pad = 24f * resources.displayMetrics.density
            GuidanceStepNavigator.RectBox(it.left - pad, it.top - pad, it.right + pad, it.bottom + pad)
        }
        if (recBox != null && clickBox != null && clickBox.intersects(recBox)) {
            clearRecoveryState()
            overlayManager.clearHighlightInstant()
            mainHandler.postDelayed(delayedRefreshRunnable, 220L)
            return
        }

        // Wrong tap detection: real user tap on another visible control in the target app
        val isRealTap = (clickedSource?.isClickable == true || clickedTexts.isNotEmpty()) && !clickRect.isEmpty
        if (isRealTap && now - lastWrongTapMs >= 1000L && now - lastStepAdvanceMs >= 700L) {
            lastWrongTapMs = now
            coordinator.onWrongTap()
            recoveryNotice = GuidedStrings.wrongTap(language)
            speakInLanguage(recoveryNotice!!)
            updateOverlayFromLiveTree(allowSkipAhead = false)
            mainHandler.postDelayed(delayedRefreshRunnable, 250L)
        }
    }

    private fun onTargetTappedSuccess() {
        lastStepAdvanceMs = System.currentTimeMillis()
        isTransitioningStep = true
        recoveryNotice = null
        recentMatchedBounds = null
        recentMatchedBoundsAtMs = 0L
        recentMatchedBoundsStep = -1
        lastScrollNoticeDir = OverlayManager.OffScreenDirection.NONE
        cancelStepTimers()

        if (lastMatchedBounds != null) {
            overlayManager.showSuccessTick()
        }
        mainHandler.removeCallbacks(finishTransitionRunnable)
        mainHandler.postDelayed(finishTransitionRunnable, SUCCESS_TICK_MS)
    }

    private fun completeAdvanceAfterTick() {
        isTransitioningStep = false
        lastMatchedBounds = null
        val nextIdx = currentStep + 1
        coordinator.advanceGuidedStep()
        if (nextIdx <= steps.lastIndex) {
            jumpToStep(nextIdx)
            lastLiveScreenSigSent = null
            updateOverlayFromLiveTree(allowSkipAhead = !liveAgentMode)
            scheduleFollowUpScans()
        } else if (liveAgentMode) {
            // In live-agent mode, keep observing the new screen until the backend emits CompleteDirective
            lastLiveScreenSigSent = null
            updateOverlayFromLiveTree(allowSkipAhead = false)
            scheduleFollowUpScans()
        } else {
            showCompletionAndScheduleDismiss()
        }
    }

    private fun showCompletionAndScheduleDismiss() {
        cancelStepTimers()
        overlayManager.showStep(
            stepIndex = steps.size,
            stepTotal = steps.size,
            captionText = completionText,
            targetBoundsPx = null,
            language = language,
            isCompletion = true,
            onRepeat = {},
            onBack = {},
            onStop = { stopGuidance() },
            onCardTap = { stopGuidance() },
        )
        speakInLanguage(completionText)
        mainHandler.removeCallbacks(completionDismissRunnable)
        mainHandler.postDelayed(completionDismissRunnable, COMPLETION_DISMISS_MS)
    }

    private fun goBackOneStep() {
        if (isTransitioningStep || currentStep <= 0) return
        jumpToStep(currentStep - 1)
        updateOverlayFromLiveTree(allowSkipAhead = false)
        scheduleFollowUpScans()
    }

    private fun advanceStepManually() {
        if (!sessionActive || isTransitioningStep || steps.isEmpty()) return
        val nextIdx = currentStep + 1
        coordinator.advanceGuidedStep()
        if (nextIdx <= steps.lastIndex) {
            jumpToStep(nextIdx)
            updateOverlayFromLiveTree(allowSkipAhead = false)
            scheduleFollowUpScans()
        } else {
            showCompletionAndScheduleDismiss()
        }
    }

    private fun collectSubtreeDetails(
        node: AccessibilityNodeInfo,
        outTexts: MutableList<String>,
        outViewIds: MutableList<String>,
        depth: Int = 0,
    ) {
        if (depth > 4 || outTexts.size > 24) return
        val hintText = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            node.hintText?.toString()
        } else {
            null
        }
        resolveDisplayText(node.text?.toString(), hintText)?.let(outTexts::add)
        node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(outTexts::add)
        node.viewIdResourceName?.trim()?.takeIf { it.isNotEmpty() }?.let(outViewIds::add)
        for (i in 0 until minOf(node.childCount, 12)) {
            node.getChild(i)?.let { collectSubtreeDetails(it, outTexts, outViewIds, depth + 1) }
        }
    }

    private fun scheduleFollowUpScans() {
        mainHandler.removeCallbacks(delayedRefreshRunnable)
        mainHandler.postDelayed(delayedRefreshRunnable, 110L)
        mainHandler.postDelayed({
            if (sessionActive && !isTransitioningStep) {
                updateOverlayFromLiveTree(allowSkipAhead = true)
            }
        }, 280L)
    }

    private fun activeAppRoots(): List<AccessibilityNodeInfo> {
        val roots = mutableListOf<AccessibilityNodeInfo>()
        val appWindows = windows
            .filter {
                it.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                    it.root?.packageName?.toString() != "ai.saarthi"
            }
            .sortedByDescending { it.layer }
        for (w in appWindows) {
            w.root?.let { roots.add(it) }
        }
        val active = rootInActiveWindow
        if (active != null && active.packageName?.toString() != "ai.saarthi" && roots.none { it == active }) {
            roots.add(active)
        }
        return roots
    }

    private fun detectKeyboardBounds(): Pair<Boolean, Float?> {
        val ime = windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD } ?: return false to null
        val r = Rect()
        ime.getBoundsInScreen(r)
        return if (!r.isEmpty && r.top > 0) true to r.top.toFloat() else false to null
    }

    private fun matchesExpectedPackage(currentPkg: String, expectedPkg: String): Boolean =
        PostconditionEvaluator.matchesPackage(currentPkg, expectedPkg)

    private fun isCandidateForStep(node: ScreenNormalizer.RawNode, step: GuidedStepSpec?): Boolean {
        if (step == null) return false
        val vid = node.viewId.orEmpty().lowercase()
        if (vid.isNotEmpty() && step.viewIdHints.any { h -> h.isNotBlank() && vid.contains(h.lowercase()) }) {
            return true
        }
        val txt = (node.text ?: node.desc).orEmpty().trim().lowercase()
        if (txt.isEmpty()) return false
        return step.labels.any { lbl ->
            val l = lbl.trim().lowercase()
            l.isNotEmpty() && (txt == l || txt.contains(l) || l.contains(txt))
        }
    }

    private fun updateOverlayFromLiveTree(allowSkipAhead: Boolean = true) {
        if (!sessionActive || steps.isEmpty() || !::overlayManager.isInitialized || isTransitioningStep) return
        var idx = currentStep.coerceIn(0, steps.lastIndex)
        val roots = activeAppRoots()
        val primaryRoot = roots.firstOrNull()
        val pkg = primaryRoot?.packageName?.toString().orEmpty()

        // Grace window while launchPackage() brings the target app to foreground: keep the bottom
        // guide bar visible immediately without scanning Saarthi's own screen or starting recovery timers.
        val pendingLaunchPkg = autoLaunchPackage
        if (pendingLaunchPkg != null) {
            if (pkg.isNotEmpty() && matchesExpectedPackage(pkg, pendingLaunchPkg)) {
                autoLaunchPackage = null
                autoLaunchGraceUntilMs = 0L
                mainHandler.removeCallbacks(autoLaunchGraceRunnable)
            } else if ((pkg.isEmpty() || pkg == "ai.saarthi") && System.currentTimeMillis() < autoLaunchGraceUntilMs) {
                showImmediateStepCard(idx)
                return
            } else if (System.currentTimeMillis() >= autoLaunchGraceUntilMs) {
                autoLaunchPackage = null
                autoLaunchGraceUntilMs = 0L
            }
        }

        // Package-based auto-advance (including single-step OPEN_APP completion when already open)
        when (
            val pkgAction = GuidanceStepNavigator.evaluateStepCompletion(
                steps = steps,
                currentIndex = idx,
                foregroundPackage = pkg,
                previousPackage = lastObservedPackage,
                snapshot = null,
                currentTargetVisible = true,
            )
        ) {
            is GuidanceStepNavigator.AdvanceAction.Complete -> {
                if (pkg.isNotEmpty()) lastObservedPackage = pkg
                showCompletionAndScheduleDismiss()
                return
            }
            is GuidanceStepNavigator.AdvanceAction.JumpTo -> {
                jumpToStep(pkgAction.index)
                idx = currentStep
                lastStepAdvanceMs = System.currentTimeMillis()
                scheduleFollowUpScans()
            }
            is GuidanceStepNavigator.AdvanceAction.Stay -> Unit
        }

        var matchedBounds: RectF? = null
        var matchedLabel: String? = null
        var offScreenDirection = OverlayManager.OffScreenDirection.NONE
        var sensitiveHold = false
        var sensitiveReason: String? = null
        var latestFastSnap: RedactedSnapshot? = null
        var primaryRawNodesForRedact: List<ScreenNormalizer.RawNode>? = null
        var primaryRootPkg: String? = null
        var primaryRootWinClass: String? = null

        val scamAlert = ScamGuard.evaluate(
            packageName = pkg,
            callActive = ScamGuard.isCallActive(this),
            language = language,
        )
        if (scamAlert.triggered) {
            coordinator.onSensitiveHold(true)
            cancelStepTimers()
            if (!lastHoldSpoken) {
                lastHoldSpoken = true
                speakInLanguage(scamAlert.speechText)
            }
            overlayManager.showStep(
                stepIndex = idx + 1,
                stepTotal = steps.size,
                captionText = "${scamAlert.captionText} (${scamAlert.continueLabel} / ${scamAlert.stopLabel})",
                targetBoundsPx = null,
                language = language,
                isHold = true,
                onRepeat = {
                    lastHoldSpoken = false
                    coordinator.onSensitiveHold(false)
                    updateOverlayFromLiveTree(allowSkipAhead = false)
                },
                onBack = {},
                onStop = { stopGuidance() },
            )
            return
        }

        val pkgCheck = SensitiveScreenDetector.evaluate(pkg, emptyList())
        if (pkgCheck.isSensitive) {
            sensitiveHold = true
            sensitiveReason = pkgCheck.reason
        }

        val dm = resources.displayMetrics
        val screenW = dm.widthPixels.toFloat().coerceAtLeast(1f)
        val screenH = dm.heightPixels.toFloat().coerceAtLeast(1f)
        if (cachedSafeTopPx < 0f || cachedNavHeightPx < 0f) {
            refreshCachedInsets()
        }
        val safeTopApprox = cachedSafeTopPx.coerceAtLeast(0f)
        val safeBottomApprox = screenH - cachedNavHeightPx.coerceAtLeast(0f)

        if (!sensitiveHold && roots.isNotEmpty()) {
            for ((rootIdx, root) in roots.withIndex()) {
                val rawNodes = mutableListOf<ScreenNormalizer.RawNode>()
                val pxBoundsList = mutableListOf<RectF>()
                val offscreenRawNodes = mutableListOf<ScreenNormalizer.RawNode>()
                val offscreenRects = mutableListOf<RectF>()
                collectNodes(
                    node = root,
                    screenW = screenW,
                    screenH = screenH,
                    safeTop = safeTopApprox,
                    safeBottom = safeBottomApprox,
                    clickableAncestorRect = null,
                    clickableAncestorId = null,
                    outNodes = rawNodes,
                    outRects = pxBoundsList,
                    offscreenNodes = offscreenRawNodes,
                    offscreenRects = offscreenRects,
                )

                // Keep target-matching, top-bar & interactive controls within 60 elements
                // while preserving exact index alignment between rawNodes and pxBoundsList.
                if (rawNodes.size > ScreenNormalizer.MAX_ELEMENTS) {
                    val activeStep = steps[idx]
                    val nextStep = steps.getOrNull(idx + 1)
                    val indexed = rawNodes.indices.sortedByDescending { i ->
                        val n = rawNodes[i]
                        val stepMatch = isCandidateForStep(n, activeStep) || isCandidateForStep(n, nextStep)
                        val topBar = (n.boundsNorm.getOrNull(1) ?: 1.0) < 0.22
                        val interactive = n.clickable || n.clickableAncestorId != null
                        when {
                            stepMatch -> 4
                            topBar && interactive -> 3
                            interactive -> 2
                            topBar -> 1
                            else -> 0
                        }
                    }.take(ScreenNormalizer.MAX_ELEMENTS).sorted()
                    val keptNodes = indexed.map { rawNodes[it] }
                    val keptRects = indexed.map { pxBoundsList[it] }
                    rawNodes.clear()
                    rawNodes.addAll(keptNodes)
                    pxBoundsList.clear()
                    pxBoundsList.addAll(keptRects)
                }

                val localEval = SensitiveScreenDetector.evaluate(pkg, rawNodes + offscreenRawNodes)
                if (localEval.isSensitive) {
                    sensitiveHold = true
                    sensitiveReason = localEval.reason
                    break
                }

                val rootPkg = root.packageName?.toString() ?: pkg
                val rootWinClass = root.className?.toString()
                val snap = ScreenNormalizer.buildLocalFastSnapshot(
                    snapshotId = "live_${System.currentTimeMillis()}",
                    packageName = rootPkg,
                    windowClass = rootWinClass,
                    rawNodes = rawNodes,
                )
                if (snap != null && latestFastSnap == null) {
                    latestFastSnap = snap
                    latestFastSnapCache = snap
                    if (snap.windowClass != null) lastWindowClass = snap.windowClass
                    primaryRawNodesForRedact = rawNodes.toList()
                    primaryLastPxBounds = pxBoundsList.toList()
                    latestPxBoundsBySnapshot[snap.snapshotId] = primaryLastPxBounds
                    while (latestPxBoundsBySnapshot.size > 4) {
                        val oldestKey = latestPxBoundsBySnapshot.keys.firstOrNull() ?: break
                        latestPxBoundsBySnapshot.remove(oldestKey)
                    }
                    primaryRootPkg = rootPkg
                    primaryRootWinClass = rootWinClass
                }
                var offSnapCache: RedactedSnapshot? = null
                fun ensureOffSnap(): RedactedSnapshot? {
                    if (offSnapCache == null && offscreenRawNodes.isNotEmpty()) {
                        offSnapCache = ScreenNormalizer.buildLocalFastSnapshot(
                            snapshotId = "off_${System.currentTimeMillis()}",
                            packageName = rootPkg,
                            windowClass = rootWinClass,
                            rawNodes = offscreenRawNodes,
                        )
                    }
                    return offSnapCache
                }

                if (snap != null) {
                    var matchCurrent = findBoundsForStep(steps[idx], snap, pxBoundsList)

                    // Check postcondition verification (covers non-click transitions & final step)
                    when (
                        val postAction = GuidanceStepNavigator.evaluateStepCompletion(
                            steps = steps,
                            currentIndex = idx,
                            foregroundPackage = snap.packageName,
                            previousPackage = lastObservedPackage,
                            snapshot = snap,
                            currentTargetVisible = (matchCurrent != null),
                        )
                    ) {
                        is GuidanceStepNavigator.AdvanceAction.Complete -> {
                            lastObservedPackage = snap.packageName
                            showCompletionAndScheduleDismiss()
                            return
                        }
                        is GuidanceStepNavigator.AdvanceAction.JumpTo -> {
                            jumpToStep(postAction.index)
                            idx = currentStep
                            lastStepAdvanceMs = System.currentTimeMillis()
                            scheduleFollowUpScans()
                            matchCurrent = findBoundsForStep(steps[idx], snap, pxBoundsList)
                        }
                        is GuidanceStepNavigator.AdvanceAction.Stay -> Unit
                    }

                    if (matchCurrent != null) {
                        matchedBounds = matchCurrent.first
                        matchedLabel = matchCurrent.second
                        break
                    }

                    if (allowSkipAhead) {
                        val skipIdx = GuidanceStepNavigator.findSkipAheadIndex(
                            steps = steps,
                            currentIndex = idx,
                            visibleSnap = snap,
                            offscreenSnap = ensureOffSnap(),
                        )
                        if (skipIdx != null) {
                            jumpToStep(skipIdx)
                            idx = currentStep
                            lastStepAdvanceMs = System.currentTimeMillis()
                            scheduleFollowUpScans()
                            val resolvedSkip = findBoundsForStep(steps[idx], snap, pxBoundsList)
                            if (resolvedSkip != null) {
                                matchedBounds = resolvedSkip.first
                                matchedLabel = resolvedSkip.second
                                break
                            }
                        }
                    }
                }

                // Check off-screen hierarchy only when visible target was not found
                val offSnap = ensureOffSnap()
                if (offSnap != null) {
                    val offMatch = findBoundsForStep(steps[idx], offSnap, offscreenRects)
                    if (offMatch != null) {
                        val r = offMatch.first
                        offScreenDirection = if (r.centerY() < safeTopApprox || (!r.isEmpty && r.bottom <= safeTopApprox + 8f)) {
                            OverlayManager.OffScreenDirection.UP
                        } else {
                            OverlayManager.OffScreenDirection.DOWN
                        }
                        break
                    }
                }

                // When the topmost window is a real popup/dialog of the same app, don't fall back
                // to highlighting controls in obscured windows behind it.
                if (rootIdx == 0 && snap != null && snap.elements.size >= 2 &&
                    roots.getOrNull(1)?.packageName?.toString() == rootPkg
                ) {
                    break
                }
            }
        }

        if (latestFastSnap != null) {
            lastObservedPackage = latestFastSnap.packageName
        } else if (pkg.isNotEmpty()) {
            lastObservedPackage = pkg
        }

        // Classify partially clipped on-screen target near top/bottom edges as off-screen
        if (!sensitiveHold && matchedBounds != null) {
            if (matchedBounds.bottom <= safeTopApprox + 4f) {
                offScreenDirection = OverlayManager.OffScreenDirection.UP
                matchedBounds = null
            } else if (matchedBounds.top >= safeBottomApprox - 4f) {
                offScreenDirection = OverlayManager.OffScreenDirection.DOWN
                matchedBounds = null
            }
        }

        lastMatchedBounds = if (sensitiveHold) null else matchedBounds

        if (sensitiveHold) {
            coordinator.onSensitiveHold(true)
            cancelStepTimers()
            // Close overlay immediately on sensitive screen halt
            overlayManager.stopGuidanceAndRestoreBubble { launchMainScreen() }
            val holdText = SensitiveScreenDetector.localizedHaltSpeech(language)
            if (!lastHoldSpoken) {
                lastHoldSpoken = true
                speakInLanguage(holdText)
                val sid = backendSessionId
                val client = backendClient
                if (sid != null && client != null) {
                    val seq = ++backendEventSeq
                    val reason = sensitiveReason ?: "sensitive_screen"
                    serviceScope.launch {
                        client.sendSensitiveHalt(sid, seq, reason)
                    }
                }
            }
            return
        } else {
            lastHoldSpoken = false
            coordinator.onSensitiveHold(false)
        }

        val currentStepSpec = steps[idx]
        val nodesToRedact = primaryRawNodesForRedact
        val rPkg = primaryRootPkg
        val rWin = primaryRootWinClass
        val rSnapId = latestFastSnap?.snapshotId ?: "live_${System.currentTimeMillis()}"
        val resolvedNull = matchedBounds == null
        if (nodesToRedact != null && rPkg != null &&
            (planAheadExecutor != null || streamClient != null || backendClient != null || (visualFallbackEnabled && resolvedNull))
        ) {
            redactionJob?.cancel()
            redactionJob = serviceScope.launch {
                val redacted = withContext(Dispatchers.Default) {
                    ScreenNormalizer.normalizeAndRedact(
                        snapshotId = rSnapId,
                        packageName = rPkg,
                        windowClass = rWin,
                        rawNodes = nodesToRedact,
                    )
                } ?: return@launch
                latestRedactedSnapshot = redacted
                val wsReady = streamClient?.isConnected() == true
                val sentOverWs = if (planAheadExecutor != null) {
                    planAheadExecutor?.onScreenUpdated(redacted, language)
                    wsReady
                } else if (wsReady && (!liveAgentMode || lastLiveScreenSigSent != redacted.signature)) {
                    val sent = streamClient?.sendScreenUpdate(redacted, currentStepSpec.stepId) == true
                    if (sent && liveAgentMode) {
                        lastLiveScreenSigSent = redacted.signature
                    }
                    sent
                } else {
                    false
                }
                if (!sentOverWs &&
                    (liveAgentMode || resolvedNull) &&
                    lastLiveScreenSigSent != redacted.signature
                ) {
                    val client = backendClient
                    val sessId = backendSessionId
                    if (client != null && sessId != null) {
                        lastLiveScreenSigSent = redacted.signature
                        val respJson = runCatching {
                            client.sendEvent(
                                sessionId = sessId,
                                eventSeq = ++backendEventSeq,
                                eventType = "SCREEN_CHANGED",
                                snapshot = redacted,
                                stepId = currentStepSpec.stepId,
                            )
                        }.getOrNull()
                        val dirObj = respJson?.optJSONObject("directive")
                        val parsedDir = dirObj?.let {
                            runCatching { DirectiveDto.fromJson(it) }.getOrNull()
                        }
                        if (parsedDir != null) {
                            mainHandler.post { applyServerDirective(parsedDir) }
                        }
                    }
                }
                if (visualFallbackEnabled &&
                    resolvedNull &&
                    VisionFallbackHelper.isTreeSparse(redacted.elements) &&
                    visionCaptureAttemptedForSig != redacted.signature
                ) {
                    captureVisionFallbackIfSparse(redacted)
                }
            }
        }

        // Manage missing target (1.2s) & off-screen & idle (15s) timers
        if (matchedBounds != null) {
            coordinator.onTargetFound()
            mainHandler.removeCallbacks(missingTargetRunnable)
            missingTargetStepIndex = -1
            if (recoveryNotice != null || recoveryBoundsPx != null || recoveryActionChips.isNotEmpty()) {
                clearRecoveryState()
            }
            lastScrollNoticeDir = OverlayManager.OffScreenDirection.NONE
            scheduleIdle15sIfNeeded()
        } else if (offScreenDirection != OverlayManager.OffScreenDirection.NONE) {
            mainHandler.removeCallbacks(missingTargetRunnable)
            missingTargetStepIndex = -1
            recoveryBoundsPx = null
            recoveryCallout = null
            recoveryActionChips = emptyList()
            recoveryChipHandler = null
            val scrollMsg = if (offScreenDirection == OverlayManager.OffScreenDirection.UP) {
                GuidedStrings.scrollUp(language)
            } else {
                GuidedStrings.scrollDown(language)
            }
            recoveryNotice = scrollMsg
            if (lastScrollNoticeDir != offScreenDirection) {
                lastScrollNoticeDir = offScreenDirection
                speakInLanguage(scrollMsg)
            }
            scheduleIdle15sIfNeeded()
        } else {
            lastScrollNoticeDir = OverlayManager.OffScreenDirection.NONE
            val curSig = (latestFastSnap ?: latestRedactedSnapshot)?.signature
            if (lastRecoverySpokenSig != null && curSig != null && lastRecoverySpokenSig != curSig) {
                recoveryTriggeredForStep = -1
                missingTargetStepIndex = -1
                clearRecoveryState()
            }
            if (missingTargetStepIndex != idx && recoveryTriggeredForStep != idx) {
                missingTargetStepIndex = idx
                mainHandler.removeCallbacks(missingTargetRunnable)
                mainHandler.postDelayed(missingTargetRunnable, MISSING_TARGET_RECOVERY_MS)
            }
            scheduleIdle15sIfNeeded()
        }

        // Speak instruction once upon entering a step
        if (lastSpokenStepIndex != idx) {
            lastSpokenStepIndex = idx
            speakInLanguage(currentStepSpec.speechText)
        }

        val callout = matchedLabel?.let { GuidedStrings.tapCallout(language, it) }
            ?: recoveryCallout
            ?: currentStepSpec.caption
        val activeBoundsPx = matchedBounds ?: recoveryBoundsPx
        val (kbVisible, kbTopPx) = detectKeyboardBounds()

        if (cardVisible) {
            overlayManager.showStep(
                stepIndex = idx + 1,
                stepTotal = steps.size,
                captionText = currentStepSpec.caption,
                targetBoundsPx = activeBoundsPx,
                targetCalloutText = callout,
                language = language,
                noticeText = recoveryNotice,
                isHold = false,
                offScreenDirection = offScreenDirection,
                strongPulse = coordinator.strongPulseActive || (matchedBounds == null && recoveryBoundsPx != null),
                options = if (matchedBounds == null) recoveryActionChips else emptyList(),
                onOptionSelected = if (matchedBounds == null) recoveryChipHandler else null,
                keyboardVisible = kbVisible,
                keyboardTopPx = kbTopPx,
                onRepeat = { speakInLanguage(recoveryNotice ?: currentStepSpec.speechText) },
                onBack = { goBackOneStep() },
                onNext = { advanceStepManually() },
                onStop = { stopGuidance() },
                targetRegionHint = currentStepSpec.regionHint,
            )
        } else {
            if (activeBoundsPx == null && offScreenDirection == OverlayManager.OffScreenDirection.NONE) {
                overlayManager.hideHighlight()
            }
        }
    }

    private fun handleStreamMessage(msg: StreamMessageDto) {
        when (msg) {
            is StreamMessageDto.Ack -> {
                backendEventSeq = maxOf(backendEventSeq, msg.ackSeq)
            }
            is StreamMessageDto.StepDirective -> {
                planAheadExecutor?.onServerStreamMessage(msg)
                    ?: mainHandler.post { applyServerDirective(msg.directive) }
            }
            is StreamMessageDto.Speak -> {
                mainHandler.post {
                    applyServerDirective(
                        DirectiveDto.Ask(
                            speechText = msg.speechText,
                            captionText = msg.captionText,
                            chips = msg.chips,
                        )
                    )
                }
            }
            is StreamMessageDto.Halt -> {
                mainHandler.post {
                    applyServerDirective(
                        DirectiveDto.Hold(
                            reason = msg.reason,
                            speechText = msg.speechText,
                            captionText = msg.captionText,
                        )
                    )
                }
            }
            else -> Unit
        }
    }

    private fun applyServerDirective(directive: DirectiveDto) {
        if (!sessionActive || !::overlayManager.isInitialized) return
        when (directive) {
            is DirectiveDto.GuideStep -> {
                val bounds = latestPxBoundsBySnapshot[directive.snapshotId] ?: primaryLastPxBounds
                val targetRect = resolveTargetRectForDirective(directive.targetId, bounds)
                lastMatchedBounds = targetRect
                mainHandler.removeCallbacks(missingTargetRunnable)
                val spokenKey = "${directive.snapshotId}:${directive.targetId}:${directive.captionText}"
                if (lastLiveSpokenKey != spokenKey) {
                    lastLiveSpokenKey = spokenKey
                    speakInLanguage(directive.speechText)
                }
                val idx = currentStep.coerceIn(0, steps.lastIndex.coerceAtLeast(0))
                val (kbVisible, kbTopPx) = detectKeyboardBounds()
                overlayManager.showStep(
                    stepIndex = directive.stepIndex.coerceAtLeast(idx + 1),
                    stepTotal = maxOf(directive.stepTotal, steps.size, 1),
                    captionText = directive.captionText,
                    targetBoundsPx = targetRect,
                    targetCalloutText = directive.captionText,
                    language = language,
                    noticeText = null,
                    isHold = false,
                    strongPulse = coordinator.strongPulseActive,
                    keyboardVisible = kbVisible,
                    keyboardTopPx = kbTopPx,
                    onRepeat = { speakInLanguage(directive.speechText) },
                    onBack = { goBackOneStep() },
                    onNext = { advanceStepManually() },
                    onStop = { stopGuidance() },
                )
            }
            is DirectiveDto.ScrollHint -> {
                val dir = if (directive.direction.equals("up", ignoreCase = true)) {
                    OverlayManager.OffScreenDirection.UP
                } else {
                    OverlayManager.OffScreenDirection.DOWN
                }
                lastMatchedBounds = null
                mainHandler.removeCallbacks(missingTargetRunnable)
                speakInLanguage(directive.speechText)
                val idx = currentStep.coerceIn(0, steps.lastIndex.coerceAtLeast(0))
                overlayManager.showStep(
                    stepIndex = idx + 1,
                    stepTotal = maxOf(steps.size, 1),
                    captionText = directive.captionText,
                    targetBoundsPx = null,
                    language = language,
                    offScreenDirection = dir,
                    onRepeat = { speakInLanguage(directive.speechText) },
                    onBack = { goBackOneStep() },
                    onNext = { advanceStepManually() },
                    onStop = { stopGuidance() },
                )
            }
            is DirectiveDto.Complete -> {
                completionText = directive.captionText.ifBlank { completionText }
                showCompletionAndScheduleDismiss()
            }
            is DirectiveDto.Hold -> {
                coordinator.onSensitiveHold(true)
                cancelStepTimers()
                lastMatchedBounds = null
                speakInLanguage(directive.speechText)
                overlayManager.showStep(
                    stepIndex = currentStep.coerceIn(0, steps.lastIndex.coerceAtLeast(0)) + 1,
                    stepTotal = maxOf(steps.size, 1),
                    captionText = directive.captionText,
                    targetBoundsPx = null,
                    language = language,
                    isHold = true,
                    onRepeat = { speakInLanguage(directive.speechText) },
                    onBack = {},
                    onStop = { stopGuidance() },
                )
            }
            is DirectiveDto.Ask -> {
                lastMatchedBounds = null
                speakInLanguage(directive.speechText)
                overlayManager.showStep(
                    stepIndex = currentStep.coerceIn(0, steps.lastIndex.coerceAtLeast(0)) + 1,
                    stepTotal = maxOf(steps.size, 1),
                    captionText = directive.captionText,
                    targetBoundsPx = null,
                    language = language,
                    options = directive.chips,
                    onOptionSelected = { chosen ->
                        val client = backendClient
                        val sid = backendSessionId
                        if (client != null && sid != null) {
                            serviceScope.launch {
                                val respJson = runCatching {
                                    client.sendEvent(
                                        sessionId = sid,
                                        eventSeq = ++backendEventSeq,
                                        eventType = "UTTERANCE",
                                        transcript = chosen,
                                        snapshot = latestRedactedSnapshot,
                                    )
                                }.getOrNull()
                                val dirObj = respJson?.optJSONObject("directive")
                                val parsedDir = dirObj?.let {
                                    runCatching { DirectiveDto.fromJson(it) }.getOrNull()
                                }
                                if (parsedDir != null) {
                                    mainHandler.post { applyServerDirective(parsedDir) }
                                }
                            }
                        }
                    },
                    onRepeat = { speakInLanguage(directive.speechText) },
                    onBack = { goBackOneStep() },
                    onStop = { stopGuidance() },
                )
            }
            is DirectiveDto.Speak -> {
                speakInLanguage(directive.speechText)
                overlayManager.showStep(
                    stepIndex = currentStep.coerceIn(0, steps.lastIndex.coerceAtLeast(0)) + 1,
                    stepTotal = maxOf(steps.size, 1),
                    captionText = directive.captionText,
                    targetBoundsPx = lastMatchedBounds,
                    language = language,
                    onRepeat = { speakInLanguage(directive.speechText) },
                    onBack = { goBackOneStep() },
                    onNext = { advanceStepManually() },
                    onStop = { stopGuidance() },
                )
            }
            is DirectiveDto.ProposeAction -> {
                lastMatchedBounds = null
                speakInLanguage(directive.speechText)
                val targetPkg = directive.packageName.ifBlank { expectedTaskPackage.orEmpty() }
                val appLabel = if (targetPkg.isNotBlank()) appLabelForPackage(targetPkg) else "App"
                val reopenChip = GuidedStrings.returnToAppChip(language, appLabel)
                overlayManager.showStep(
                    stepIndex = currentStep.coerceIn(0, steps.lastIndex.coerceAtLeast(0)) + 1,
                    stepTotal = maxOf(steps.size, 1),
                    captionText = directive.captionText,
                    targetBoundsPx = null,
                    language = language,
                    options = if (targetPkg.isNotBlank()) listOf(reopenChip) else emptyList(),
                    onOptionSelected = if (targetPkg.isNotBlank()) {
                        {
                            val plan = AppLaunchHelper.inspectApp(packageManager, targetPkg, appLabel, language)
                            AppLaunchHelper.launchOrOpenStore(this, plan)
                        }
                    } else {
                        null
                    },
                    onRepeat = { speakInLanguage(directive.speechText) },
                    onBack = { goBackOneStep() },
                    onStop = { stopGuidance() },
                )
            }
            else -> Unit
        }
    }

    private fun scheduleIdle15sIfNeeded() {
        if (!coordinator.strongPulseActive) {
            mainHandler.removeCallbacks(idle15sRunnable)
            mainHandler.postDelayed(idle15sRunnable, IDLE_ESCALATION_MS)
        }
    }

    private fun triggerTargetMissingRecovery() {
        if (!sessionActive || isTransitioningStep || steps.isEmpty()) return
        if (lastMatchedBounds != null) return
        val idx = currentStep.coerceIn(0, steps.lastIndex)
        val snapForDiagnosis = latestFastSnapCache ?: latestRedactedSnapshot
        val curSig = snapForDiagnosis?.signature
        if (recoveryTriggeredForStep == idx && lastRecoverySpokenSig == curSig) return
        recoveryTriggeredForStep = idx
        lastRecoverySpokenSig = curSig

        coordinator.onTargetMissing()

        val diagnosis = GuidanceStepNavigator.diagnoseWrongScreen(
            steps = steps,
            currentIndex = idx,
            expectedAppPackage = expectedTaskPackage,
            snapshot = snapForDiagnosis,
        )
        when (diagnosis) {
            is GuidanceStepNavigator.WrongScreenDiagnosis.BacktrackedToStep -> {
                jumpToStep(diagnosis.stepIndex)
                val backCaption = steps[diagnosis.stepIndex].caption
                val msg = GuidedStrings.backtrackedNotice(language, backCaption)
                recoveryNotice = msg
                speakInLanguage(msg)
                updateOverlayFromLiveTree(allowSkipAhead = false)
                return
            }
            is GuidanceStepNavigator.WrongScreenDiagnosis.LeftTargetApp -> {
                val appLabel = appLabelForPackage(diagnosis.expectedPackage)
                val msg = GuidedStrings.leftTargetApp(language, appLabel)
                recoveryBoundsPx = null
                recoveryCallout = null
                recoveryNotice = msg
                recoveryActionChips = listOf(GuidedStrings.returnToAppChip(language, appLabel))
                recoveryChipHandler = {
                    val launchPlan = AppLaunchHelper.inspectApp(
                        packageManager,
                        diagnosis.expectedPackage,
                        appLabel,
                        language,
                    )
                    AppLaunchHelper.launchOrOpenStore(this, launchPlan)
                }
                speakInLanguage(msg)
                updateOverlayFromLiveTree(allowSkipAhead = false)
                return
            }
            is GuidanceStepNavigator.WrongScreenDiagnosis.UnexpectedDialog -> {
                val bounds = snapForDiagnosis?.let {
                    latestPxBoundsBySnapshot[it.snapshotId] ?: primaryLastPxBounds
                }
                val rect = resolveTargetRectForDirective(diagnosis.dismissElementId, bounds)
                val msg = GuidedStrings.unexpectedDialog(language, diagnosis.dismissLabel)
                recoveryBoundsPx = rect
                recoveryCallout = GuidedStrings.tapCallout(language, diagnosis.dismissLabel)
                recoveryNotice = msg
                recoveryActionChips = emptyList()
                recoveryChipHandler = null
                speakInLanguage(msg)
                updateOverlayFromLiveTree(allowSkipAhead = false)
            }
            is GuidanceStepNavigator.WrongScreenDiagnosis.WrongSubScreen -> {
                val bounds = snapForDiagnosis?.let {
                    latestPxBoundsBySnapshot[it.snapshotId] ?: primaryLastPxBounds
                }
                val rect = resolveTargetRectForDirective(diagnosis.backElementId, bounds)
                val msg = GuidedStrings.wrongSubScreen(language, diagnosis.detectedHeader)
                val backChip = GuidedStrings.goBackChip(language)
                recoveryBoundsPx = rect
                recoveryCallout = backChip
                recoveryNotice = msg
                recoveryActionChips = listOf(backChip)
                // Guide-only: never press Back for the user. Re-explain and keep the
                // highlight on the resolved Back control; the user's own press is
                // picked up by the normal event pipeline.
                recoveryChipHandler = {
                    val hint = GuidedStrings.pressBackHint(language, hasVisibleBack = rect != null)
                    recoveryNotice = hint
                    speakInLanguage(hint)
                    if (sessionActive && !isTransitioningStep) {
                        updateOverlayFromLiveTree(allowSkipAhead = false)
                    }
                }
                speakInLanguage(msg)
                updateOverlayFromLiveTree(allowSkipAhead = false)
            }
            is GuidanceStepNavigator.WrongScreenDiagnosis.OnTrack -> {
                val missingText = GuidedStrings.targetMissing(language)
                recoveryNotice = missingText
                speakInLanguage(missingText)
                updateOverlayFromLiveTree(allowSkipAhead = false)
            }
        }

        val client = backendClient
        val sessId = backendSessionId
        val snap = latestRedactedSnapshot
        val stepSpec = steps[idx]
        if (client != null && sessId != null && snap != null) {
            val capturedTurn = coordinator.turnId
            recoveryJob?.cancel()
            recoveryJob = serviceScope.launch {
                val directive = runCatching {
                    client.recoverMissingTarget(
                        sessionId = sessId,
                        eventSeq = ++backendEventSeq,
                        snapshot = snap,
                        stepId = stepSpec.stepId,
                        expectedPackage = stepSpec.expectedPackage ?: expectedTaskPackage,
                        language = language,
                    )
                }.getOrNull()
                if (!sessionActive || isTransitioningStep || currentStep != idx || !coordinator.isCurrentTurn(capturedTurn)) return@launch
                if (directive != null) {
                    when (directive) {
                        is DirectiveDto.GuideStep,
                        is DirectiveDto.ProposeAction,
                        is DirectiveDto.Ask -> applyServerDirective(directive)
                        else -> if (directive.captionText.isNotBlank()) {
                            recoveryNotice = directive.captionText
                            if (directive.speechText.isNotBlank() && directive.speechText != recoveryNotice) {
                                speakInLanguage(directive.speechText)
                            }
                            updateOverlayFromLiveTree(allowSkipAhead = false)
                        }
                    }
                }
            }
        }
    }

    private fun triggerIdleEscalation() {
        if (!sessionActive || isTransitioningStep || steps.isEmpty()) return
        if (coordinator.currentState == SessionCoordinator.State.SENSITIVE_HOLD) return
        if (!coordinator.onIdle15s()) return
        val idx = currentStep.coerceIn(0, steps.lastIndex)
        speakInLanguage(steps[idx].speechText)
        updateOverlayFromLiveTree(allowSkipAhead = false)
    }

    private fun speakInLanguage(text: String) {
        if (!::ttsSpeaker.isInitialized || text.isBlank()) return
        if (VoiceController.isAnyListening) return
        ttsSpeaker.speak(text, GuidedStrings.localeFor(language))
    }

    private fun findBoundsForStep(
        step: GuidedStepSpec,
        snap: RedactedSnapshot,
        pxBoundsList: List<RectF>,
    ): Pair<RectF, String?>? {
        val spec = TargetSpecDto(
            labels = step.labels,
            viewIdHints = step.viewIdHints,
            roles = step.roles,
            regionHint = step.regionHint,
        )
        val res = StepResolver.resolve(spec, snap)
        val elId = res.elementId ?: return fallbackOverflowMatch(step, snap, pxBoundsList)
        val elIdx = elId.removePrefix("e").toIntOrNull() ?: return null
        if (elIdx !in pxBoundsList.indices) return null
        val el = snap.elements.getOrNull(elIdx)
        val label = el?.text ?: el?.contentDesc ?: step.labels.firstOrNull()
        return pxBoundsList[elIdx] to label
    }

    private fun fallbackOverflowMatch(
        step: GuidedStepSpec,
        snap: RedactedSnapshot,
        pxBoundsList: List<RectF>,
    ): Pair<RectF, String?>? {
        if (step.regionHint != "top_right") return null
        val matchIdx = GuidanceStepNavigator.resolveTopRightOverflowFallback(snap) ?: return null
        val rect = pxBoundsList.getOrNull(matchIdx) ?: return null
        val el = snap.elements.getOrNull(matchIdx)
        return rect to (el?.contentDesc ?: el?.text ?: "More options")
    }

    fun updateBackendBaseUrl(url: String?) {
        BackendConfig.set(url)
        val eff = BackendConfig.baseUrl ?: return
        backendClient = BackendClient(eff, TokenStore()).apply {
            backendDeviceJwt?.let { setDeviceJwt(it) }
        }
    }

    /**
     * Launches Circle-to-Ask over the current foreground app:
     * resolves circled controls against RedactedSnapshot first (ACCESSIBILITY_ONLY)
     * and escalates to HYBRID / VISION_ONLY with blurred crops and backend /circle-ask
     * only when visualFallbackEnabled is true.
     */
    fun startCircleToAsk(
        lang: String = this.language,
        backendUrl: String? = null,
        sessionId: String? = null,
        deviceJwt: String? = null,
    ) {
        if (!::overlayManager.isInitialized) overlayManager = OverlayManager(this)
        ensureTtsInitialized()
        this.language = GuidedStrings.normalizeLang(lang)

        val effectiveUrl = backendUrl?.takeIf { it.isNotBlank() } ?: BackendConfig.baseUrl
        if (!effectiveUrl.isNullOrBlank() && !sessionId.isNullOrBlank() && !deviceJwt.isNullOrBlank()) {
            BackendConfig.set(effectiveUrl)
            backendDeviceJwt = deviceJwt
            backendClient = BackendClient(effectiveUrl, TokenStore()).apply { setDeviceJwt(deviceJwt) }
            backendSessionId = sessionId
        }

        val dm = resources.displayMetrics
        val screenW = dm.widthPixels.coerceAtLeast(1)
        val screenH = dm.heightPixels.coerceAtLeast(1)
        val snapshot = captureCurrentRedactedSnapshot(screenW.toFloat(), screenH.toFloat())
        val hint = when (this.language) {
            "ta" -> "நீங்கள் அறிய விரும்பும் பகுதியை வட்டமிடுங்கள்"
            "hi" -> "जिस चीज़ के बारे में पूछना है, उस पर घेरा बनाएँ"
            else -> "Circle or tap anything on screen to ask"
        }

        val pixelCapturer: (((Result<Bitmap>) -> Unit) -> Unit)? =
            if (visualFallbackEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                { cb ->
                    takeScreenshot(
                        Display.DEFAULT_DISPLAY,
                        mainExecutor,
                        object : TakeScreenshotCallback {
                            override fun onSuccess(screenshot: ScreenshotResult) {
                                val hw = screenshot.hardwareBuffer
                                val swBmp = Bitmap.wrapHardwareBuffer(hw, screenshot.colorSpace)
                                    ?.copy(Bitmap.Config.ARGB_8888, false)
                                hw.close()
                                if (swBmp != null) {
                                    cb(Result.success(swBmp))
                                } else {
                                    cb(Result.failure(IllegalStateException("empty screenshot")))
                                }
                            }

                            override fun onFailure(errorCode: Int) {
                                cb(Result.failure(IllegalStateException("screenshot_error_$errorCode")))
                            }
                        },
                    )
                }
            } else {
                null
            }

        overlayManager.showCircleSelection(
            hintText = hint,
            onSelectionComplete = { pts, shape ->
                circleSession.onSelectionDrawn(
                    path = pts,
                    shape = shape,
                    snapshot = snapshot,
                    screenWidthPx = screenW,
                    screenHeightPx = screenH,
                    languageCode = this.language,
                    capturePixels = pixelCapturer,
                ) { ctx ->
                    val el = ctx.target.element
                    val label = el?.text?.takeIf { it.isNotBlank() }
                        ?: el?.contentDesc?.takeIf { it.isNotBlank() }
                        ?: ctx.target.selectedText
                    val route = ModelRouter.route(
                        ModelRouter.Task.SCREEN_REASONING,
                        ModelRouter.Requirements(
                            needsVision = ctx.strategy.needsPixels,
                            visualFallbackEnabled = visualFallbackEnabled,
                        ),
                    )
                    val localMsg = when {
                        route is ModelRouter.Route.Unavailable ->
                            when (this.language) {
                                "ta" -> "இதில் எழுத்து இல்லை. அமைப்புகளில் காட்சி உதவியை இயக்கவும்."
                                "hi" -> "इस हिस्से में कोई पाठ नहीं मिला। सेटिंग्स में विज़ुअल सहायता चालू करें।"
                                else -> "No readable label here. Turn on Visual fallback in Preferences to inspect icons."
                            }
                        label.isNotBlank() ->
                            when (this.language) {
                                "ta" -> "இது '$label'. ${ctx.target.surroundingContext}".trim()
                                "hi" -> "यह '$label' है। ${ctx.target.surroundingContext}".trim()
                                else -> "Selected '$label' (${ctx.strategy.mode.name.lowercase()}). ${ctx.target.surroundingContext}".trim()
                            }
                        else ->
                            when (this.language) {
                                "ta" -> "இந்தப் பகுதியை அடையாளம் காண முடியவில்லை."
                                "hi" -> "इस हिस्से की पहचान नहीं हो सकी।"
                                else -> "Couldn't identify anything readable in that area."
                            }
                    }

                    val targetBounds = el?.boundsNorm?.takeIf { it.size >= 4 }?.let { b ->
                        RectF(b[0] * screenW, b[1] * screenH, b[2] * screenW, b[3] * screenH)
                    }
                    fun renderCircleReply(text: String) {
                        speakInLanguage(text)
                        overlayManager.showStep(
                            stepIndex = 1,
                            stepTotal = 1,
                            captionText = text,
                            targetBoundsPx = targetBounds,
                            language = this.language,
                            isCompletion = targetBounds == null,
                            onRepeat = { speakInLanguage(text) },
                            onBack = {},
                            onStop = {
                                circleSession.clear()
                                overlayManager.stopGuidanceAndRestoreBubble { launchMainScreen() }
                            },
                        )
                    }

                    // Render fast on-device explanation immediately if pixels aren't still arriving
                    if (ctx.bitmap == null) {
                        renderCircleReply(localMsg)
                    }

                    // Escalate to backend /circle-ask when connected and either text or blurred pixels are ready
                    val client = backendClient
                    val sid = backendSessionId
                    if (client != null && sid != null && snapshot != null && route !is ModelRouter.Route.Unavailable) {
                        val imgB64 = if (ctx.strategy.needsPixels && visualFallbackEnabled && ctx.bitmap != null) {
                            val marks = VisionFallbackHelper.assignNumberedMarks(snapshot.elements)
                            val bytes = VisionFallbackHelper.blurAndAnnotateForUpload(ctx.bitmap, snapshot.elements, marks)
                            Base64.encodeToString(bytes, Base64.NO_WRAP)
                        } else {
                            null
                        }
                        if (!ctx.strategy.needsPixels || imgB64 != null) {
                            val gen = circleSession.generation
                            serviceScope.launch {
                                val remote = client.circleAsk(
                                    sessionId = sid,
                                    snapshot = snapshot,
                                    selectedText = label,
                                    surroundingContext = ctx.target.surroundingContext,
                                    perceptionMode = ctx.strategy.mode.name,
                                    targetElementId = el?.id,
                                    language = this@SaarthiAccessibilityService.language,
                                    imageBase64 = imgB64,
                                )
                                if (remote != null && circleSession.generation == gen) {
                                    renderCircleReply(remote.captionText)
                                }
                            }
                        }
                    }
                }
            },
            onCancel = {
                circleSession.clear()
                overlayManager.stopGuidanceAndRestoreBubble { launchMainScreen() }
            },
        )
    }

    private fun captureCurrentRedactedSnapshot(screenW: Float, screenH: Float): RedactedSnapshot? {
        val root = activeAppRoots().firstOrNull() ?: return latestRedactedSnapshot
        val rawNodes = mutableListOf<ScreenNormalizer.RawNode>()
        val pxRects = mutableListOf<RectF>()
        val offNodes = mutableListOf<ScreenNormalizer.RawNode>()
        val offRects = mutableListOf<RectF>()
        collectNodes(
            node = root,
            screenW = screenW,
            screenH = screenH,
            safeTop = 0f,
            safeBottom = screenH,
            clickableAncestorRect = null,
            clickableAncestorId = null,
            outNodes = rawNodes,
            outRects = pxRects,
            offscreenNodes = offNodes,
            offscreenRects = offRects,
        )
        return ScreenNormalizer.normalizeAndRedact(
            snapshotId = "circle_${System.currentTimeMillis()}",
            packageName = root.packageName?.toString().orEmpty(),
            windowClass = root.className?.toString(),
            rawNodes = rawNodes,
        )
    }

    private fun collectNodes(
        node: AccessibilityNodeInfo,
        screenW: Float,
        screenH: Float,
        safeTop: Float,
        safeBottom: Float,
        clickableAncestorRect: Rect?,
        clickableAncestorId: String?,
        outNodes: MutableList<ScreenNormalizer.RawNode>,
        outRects: MutableList<RectF>,
        offscreenNodes: MutableList<ScreenNormalizer.RawNode>,
        offscreenRects: MutableList<RectF>,
    ) {
        if (outNodes.size >= MAX_SCAN_NODES) return
        val visible = node.isVisibleToUser
        val rect = Rect()
        node.getBoundsInScreen(rect)

        val selfClickable = node.isClickable ||
            node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }
        val nextClickableRect = if (selfClickable && !rect.isEmpty) rect else clickableAncestorRect

        val rawText = node.text?.toString()
        val hintText = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            node.hintText?.toString()
        } else {
            null
        }
        val text = resolveDisplayText(rawText, hintText)
        val desc = node.contentDescription?.toString()
        val viewId = node.viewIdResourceName
        val isOverflowHint = viewId?.contains("overflow", ignoreCase = true) == true
        val meaningful = !text.isNullOrBlank() || !desc.isNullOrBlank() || selfClickable || isOverflowHint

        var nextClickableAncestorId = clickableAncestorId
        if (meaningful && !rect.isEmpty) {
            val drawRect = if (!selfClickable && clickableAncestorRect != null) clickableAncestorRect else rect
            val raw = ScreenNormalizer.RawNode(
                text = text,
                desc = desc,
                viewId = viewId,
                role = mapRole(node.className?.toString()),
                boundsNorm = listOf(
                    (drawRect.left / screenW).toDouble().coerceIn(0.0, 1.0),
                    (drawRect.top / screenH).toDouble().coerceIn(0.0, 1.0),
                    (drawRect.right / screenW).toDouble().coerceIn(0.0, 1.0),
                    (drawRect.bottom / screenH).toDouble().coerceIn(0.0, 1.0),
                ),
                clickable = selfClickable,
                checked = node.isChecked,
                visible = true,
                isPassword = node.isPassword,
                inputType = node.inputType,
                scrollable = node.isScrollable,
                clickableAncestorId = if (!selfClickable) clickableAncestorId else null,
            )
            val inVisibleVerticalBand = visible && drawRect.bottom > safeTop * 0.5f && drawRect.top < safeBottom
            if (inVisibleVerticalBand) {
                val addedIndex = outNodes.size
                if (selfClickable) {
                    nextClickableAncestorId = "e$addedIndex"
                }
                outNodes.add(raw)
                outRects.add(RectF(drawRect))
            } else {
                offscreenNodes.add(raw)
                offscreenRects.add(RectF(drawRect))
            }
        }
        for (i in 0 until node.childCount) {
            if (outNodes.size >= MAX_SCAN_NODES) break
            val child = node.getChild(i) ?: continue
            collectNodes(
                node = child,
                screenW = screenW,
                screenH = screenH,
                safeTop = safeTop,
                safeBottom = safeBottom,
                clickableAncestorRect = nextClickableRect,
                clickableAncestorId = nextClickableAncestorId,
                outNodes = outNodes,
                outRects = outRects,
                offscreenNodes = offscreenNodes,
                offscreenRects = offscreenRects,
            )
        }
    }

    private fun captureVisionFallbackIfSparse(snap: RedactedSnapshot) {
        if (!visualFallbackEnabled || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        visionCaptureAttemptedForSig = snap.signature
        val marks = VisionFallbackHelper.assignNumberedMarks(snap.elements)
        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            mainExecutor,
            object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    val hw = screenshot.hardwareBuffer
                    val swBmp = Bitmap.wrapHardwareBuffer(hw, screenshot.colorSpace)
                        ?.copy(Bitmap.Config.ARGB_8888, false)
                    hw.close()
                    if (swBmp != null) {
                        VisionFallbackHelper.blurAndAnnotateForUpload(swBmp, snap.elements, marks)
                        swBmp.recycle()
                    }
                }

                override fun onFailure(errorCode: Int) {
                    if (VisionFallbackHelper.isSecureScreenshotError(errorCode)) {
                        // Secure window -> immediate local sensitive halt without retry
                        mainHandler.post {
                            if (sessionActive) {
                                stopGuidance()
                                val client = backendClient
                                val sid = backendSessionId
                                if (client != null && sid != null) {
                                    val seq = ++backendEventSeq
                                    serviceScope.launch(Dispatchers.IO) {
                                        client.sendSensitiveHalt(sid, seq, "SECURE_SCREENSHOT")
                                    }
                                }
                            }
                        }
                    }
                }
            },
        )
    }

    private fun mapRole(className: String?): String {
        val c = className.orEmpty().lowercase()
        return when {
            "imagebutton" in c -> "image_button"
            "button" in c -> "button"
            "edittext" in c -> "edit_text"
            "radiobutton" in c -> "radio"
            "checkbox" in c -> "checkbox"
            "switch" in c -> "switch"
            "textview" in c -> "text"
            "imageview" in c -> "image"
            else -> "other"
        }
    }
}
