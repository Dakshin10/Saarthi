package ai.saarthi.accessibility

import ai.saarthi.MainActivity
import ai.saarthi.circle.CircleSession
import ai.saarthi.circle.SelectionBox
import ai.saarthi.circle.SelectionPoint
import ai.saarthi.circle.SelectionShape
import ai.saarthi.net.BackendClient
import ai.saarthi.net.TokenStore
import ai.saarthi.net.model.TargetSpecDto
import ai.saarthi.overlay.FloatingOverlayService
import ai.saarthi.overlay.GuidedStrings
import ai.saarthi.overlay.MicBubbleView
import ai.saarthi.overlay.OverlayManager
import ai.saarthi.resolve.StepResolver
import ai.saarthi.screen.RedactedSnapshot
import ai.saarthi.screen.Redactor
import ai.saarthi.screen.ScreenNormalizer
import ai.saarthi.session.SessionCoordinator
import ai.saarthi.voice.TtsSpeaker
import ai.saarthi.voice.VoiceController
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray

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

        private const val DEBOUNCE_REANCHOR_MS = 150L
        private const val SUCCESS_TICK_MS = 400L
        private const val MISSING_TARGET_RECOVERY_MS = 3000L
        private const val IDLE_ESCALATION_MS = 15_000L
        private const val COMPLETION_DISMISS_MS = 4000L
    }

    data class GuidedStepSpec(
        val stepId: String? = null,
        val caption: String,
        val speechText: String,
        val labels: List<String>,
        val viewIdHints: List<String>,
        val roles: List<String>,
        val regionHint: String?,
        val expectedPackage: String?,
    )

    private lateinit var overlayManager: OverlayManager
    private lateinit var ttsSpeaker: TtsSpeaker
    private val coordinator = SessionCoordinator()
    private val circleSession = CircleSession()
    private val debouncer by lazy {
        EventDebouncer(
            windowDebounceMs = DEBOUNCE_REANCHOR_MS,
            contentDebounceMs = DEBOUNCE_REANCHOR_MS,
            ownPackage = packageName,
        )
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var sessionActive = false
    private var cardVisible = true
    private var isTransitioningStep = false
    private var steps: List<GuidedStepSpec> = emptyList()
    private var currentStep = 0
    private var language = "en"
    private var completionText = ""
    private var lastMatchedBounds: RectF? = null
    private var lastStepAdvanceMs: Long = 0L
    private var lastWrongTapMs: Long = 0L
    private var lastSpokenStepIndex: Int = -1
    private var lastScrollNoticeDir = OverlayManager.OffScreenDirection.NONE
    private var lastHoldSpoken = false
    private var recoveryNotice: String? = null
    private var latestRedactedSnapshot: RedactedSnapshot? = null
    private var lastHighlightSignature: String? = null
    private var lastEventUptimeMs: Long = 0L
    private var awaitingResettle: Boolean = false
    private var missingTargetStepIndex: Int = -1
    private var recoveryTriggeredForStep: Int = -1
    private var trailingToken: Long = 0L

    private var backendClient: BackendClient? = null
    private var backendSessionId: String? = null
    private var backendEventSeq: Int = 0
    private var recoveryJob: Job? = null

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

    private val debouncedReanchorRunnable: Runnable = Runnable {
        if (sessionActive && !isTransitioningStep && debouncer.shouldExecuteTrailing(trailingToken)) {
            if (awaitingResettle && !isSettled()) {
                debouncer.scheduleTrailing("recheck", DEBOUNCE_REANCHOR_MS)?.let { (token, delayMs) ->
                    trailingToken = token
                    mainHandler.postDelayed(debouncedReanchorRunnable, delayMs)
                }
                return@Runnable
            }
            awaitingResettle = false
            updateOverlayFromLiveTree(allowSkipAhead = true)
        }
    }

    private fun isSettled(quietMs: Long = 200L): Boolean =
        SystemClock.uptimeMillis() - lastEventUptimeMs >= quietMs

    private val missingTargetRunnable = Runnable {
        triggerTargetMissingRecovery()
    }

    private val idle15sRunnable = Runnable {
        triggerIdleEscalation()
    }

    private val completionDismissRunnable = Runnable {
        if (sessionActive) stopGuidance()
    }

    override fun onServiceConnected() {
        instance = this
        overlayManager = OverlayManager(this)
        ensureTtsInitialized()
        val info = serviceInfo ?: AccessibilityServiceInfo()
        info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
            AccessibilityEvent.TYPE_WINDOWS_CHANGED or
            AccessibilityEvent.TYPE_VIEW_SCROLLED or
            AccessibilityEvent.TYPE_VIEW_CLICKED
        info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
        info.flags = AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
            AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
            AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
        info.notificationTimeout = 100
        serviceInfo = info
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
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
            ttsSpeaker = TtsSpeaker(this) { VoiceController.isAnyListening }.apply { init() }
        }
    }

    private fun launchMainScreen() {
        val launch = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(launch)
    }

    fun updateLanguage(lang: String) {
        language = GuidedStrings.normalizeLang(lang)
    }

    fun repeatCurrentStep() {
        if (!sessionActive || steps.isEmpty()) return
        val idx = currentStep.coerceIn(0, steps.lastIndex)
        speakInLanguage(steps[idx].speechText)
    }

    fun goBackStep() {
        if (sessionActive) goBackOneStep()
    }

    fun slowerSpeech() {
        if (::ttsSpeaker.isInitialized) ttsSpeaker.slower()
    }

    fun confirmLocalYes() {
        coordinator.onLocalYes()
    }

    fun showBubbleOnly() {
        if (!::overlayManager.isInitialized) overlayManager = OverlayManager(this)
        overlayManager.showFloatingBubble(
            onTap = {
                if (sessionActive && steps.isNotEmpty()) {
                    cardVisible = !cardVisible
                    if (cardVisible) updateOverlayFromLiveTree(allowSkipAhead = false) else overlayManager.hideStepCard()
                } else {
                    FloatingOverlayService.toggleVoice(this, language)
                }
            },
            state = MicBubbleView.BubbleState.IDLE,
            onLongPress = { enterCircleSelectionMode() },
        )
    }

    /** Explicitly user-initiated Circle-to-Understand (accessibility-text-only, zero screenshots). */
    fun enterCircleSelectionMode() {
        if (!::overlayManager.isInitialized) overlayManager = OverlayManager(this)
        overlayManager.showCircleSelection(
            hintText = GuidedStrings.circleHint(language),
            onSelectionComplete = { pts, shape -> handleCircleSelection(pts, shape) },
            onCancel = { showBubbleOnly() },
        )
    }

    private fun handleCircleSelection(points: List<SelectionPoint>, shape: SelectionShape) {
        val roots = activeAppRoots()
        val primaryRoot = roots.firstOrNull() ?: return
        val pkg = primaryRoot.packageName?.toString().orEmpty()
        val dm = resources.displayMetrics
        val screenW = dm.widthPixels.toFloat().coerceAtLeast(1f)
        val screenH = dm.heightPixels.toFloat().coerceAtLeast(1f)
        val rawNodes = mutableListOf<ai.saarthi.screen.ScreenNormalizer.RawNode>()
        val pxBounds = mutableListOf<RectF>()
        val offNodes = mutableListOf<ai.saarthi.screen.ScreenNormalizer.RawNode>()
        val offRects = mutableListOf<RectF>()
        collectNodes(primaryRoot, screenW, screenH, 0f, screenH, null, rawNodes, pxBounds, offNodes, offRects)
        val snap = ScreenNormalizer.normalizeAndRedact(
            snapshotId = "circle_${System.currentTimeMillis()}",
            packageName = pkg,
            windowClass = primaryRoot.className?.toString(),
            rawNodes = rawNodes,
        ) ?: return
        val placed = snap.elements.map { el ->
            val left = ((el.boundsNorm.getOrNull(0) ?: 0f) * screenW).toInt()
            val top = ((el.boundsNorm.getOrNull(1) ?: 0f) * screenH).toInt()
            val right = ((el.boundsNorm.getOrNull(2) ?: 0f) * screenW).toInt()
            val bottom = ((el.boundsNorm.getOrNull(3) ?: 0f) * screenH).toInt()
            val elLeft = el.boundsNorm.getOrNull(0) ?: 0f
            val elTop = el.boundsNorm.getOrNull(1) ?: 0f
            val elRight = el.boundsNorm.getOrNull(2) ?: 0f
            val elBottom = el.boundsNorm.getOrNull(3) ?: 0f
            val matchingRaw = rawNodes.firstOrNull { raw ->
                raw.boundsNorm.size >= 4 &&
                    kotlin.math.abs(raw.boundsNorm[0].toFloat() - elLeft) < 0.002f &&
                    kotlin.math.abs(raw.boundsNorm[1].toFloat() - elTop) < 0.002f &&
                    kotlin.math.abs(raw.boundsNorm[2].toFloat() - elRight) < 0.002f &&
                    kotlin.math.abs(raw.boundsNorm[3].toFloat() - elBottom) < 0.002f
            } ?: rawNodes.firstOrNull { raw ->
                raw.boundsNorm.size >= 4 &&
                    kotlin.math.abs(raw.boundsNorm[0].toFloat() - elLeft) < 0.002f &&
                    kotlin.math.abs(raw.boundsNorm[1].toFloat() - elTop) < 0.002f
            }
            CircleSession.PlacedNode(
                element = el,
                box = SelectionBox(left, top, right, bottom),
                rawTextForScamSignalsOnly = listOfNotNull(matchingRaw?.text, matchingRaw?.desc)
                    .joinToString(" ")
                    .ifBlank { null },
                isPassword = matchingRaw?.isPassword == true,
            )
        }
        val result = circleSession.analyzeSelection(points, shape, snap, placed, language)
        val message = result.blockedMessage
            ?: result.assessment?.guidanceText
            ?: GuidedStrings.circleNothingFound(language)
        speakInLanguage(message)
        overlayManager.showStep(
            stepIndex = 1,
            stepTotal = 1,
            captionText = message,
            targetBoundsPx = null,
            language = language,
            isCompletion = true,
            onRepeat = { speakInLanguage(message) },
            onBack = {},
            onStop = {
                circleSession.clear()
                overlayManager.stopGuidanceAndRestoreBubble { showBubbleOnly() }
            },
        )
    }

    fun updateBubbleState(state: MicBubbleView.BubbleState) {
        if (::overlayManager.isInitialized) {
            overlayManager.updateBubbleState(state)
        }
    }

    fun startGuidance(
        stepsJson: String,
        language: String = "en",
        completionText: String = "",
        backendUrl: String? = null,
        sessionId: String? = null,
        deviceJwt: String? = null,
        eventSeq: Int = 0,
    ) {
        if (!::overlayManager.isInitialized) overlayManager = OverlayManager(this)
        ensureTtsInitialized()
        cancelAllGuidedTimers()

        this.language = GuidedStrings.normalizeLang(language)
        this.completionText = completionText.ifBlank { GuidedStrings.defaultDone(this.language) }
        steps = parseSteps(stepsJson)
        currentStep = 0
        lastMatchedBounds = null
        lastStepAdvanceMs = 0L
        lastWrongTapMs = 0L
        lastSpokenStepIndex = -1
        lastScrollNoticeDir = OverlayManager.OffScreenDirection.NONE
        lastHoldSpoken = false
        recoveryNotice = null
        latestRedactedSnapshot = null
        missingTargetStepIndex = -1
        recoveryTriggeredForStep = -1
        isTransitioningStep = false

        if (!backendUrl.isNullOrBlank() && !sessionId.isNullOrBlank() && !deviceJwt.isNullOrBlank()) {
            backendClient = BackendClient(backendUrl, TokenStore()).apply { setDeviceJwt(deviceJwt) }
            backendSessionId = sessionId
            backendEventSeq = eventSeq
        } else {
            backendClient = null
            backendSessionId = null
            backendEventSeq = 0
        }

        if (steps.isEmpty()) {
            sessionActive = false
            return
        }

        sessionActive = true
        cardVisible = true
        debouncer.reset()
        coordinator.startGuidedFlow(steps.size)
        updateOverlayFromLiveTree(allowSkipAhead = true)
        scheduleFollowUpScans()
    }

    private fun parseSteps(stepsJson: String): List<GuidedStepSpec> = runCatching {
        val arr = JSONArray(stepsJson)
        (0 until arr.length()).map { i ->
            val obj = arr.getJSONObject(i)
            val cap = obj.optString("caption", "Next step")
            val speech = obj.optString("speechText", cap).ifBlank { cap }
            GuidedStepSpec(
                stepId = if (obj.isNull("stepId")) null else obj.optString("stepId", "").takeIf { it.isNotEmpty() },
                caption = cap,
                speechText = speech,
                labels = jsonList(obj.optJSONArray("labels")),
                viewIdHints = jsonList(obj.optJSONArray("viewIdHints")),
                roles = jsonList(obj.optJSONArray("roles")),
                regionHint = if (obj.isNull("regionHint")) null else obj.optString("regionHint", "").takeIf { it.isNotEmpty() },
                expectedPackage = if (obj.isNull("expectedPackage")) null else obj.optString("expectedPackage", "").takeIf { it.isNotEmpty() },
            )
        }
    }.getOrDefault(emptyList())

    private fun jsonList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optString(it, "").takeIf { s -> s.isNotEmpty() } }
    }

    fun stopGuidance() {
        sessionActive = false
        isTransitioningStep = false
        steps = emptyList()
        lastMatchedBounds = null
        lastSpokenStepIndex = -1
        recoveryNotice = null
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
        cancelStepTimers()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event != null && (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            debugEventObserver?.invoke(event)
        }
        if (!sessionActive) return
        event ?: return
        val pkg = event.packageName?.toString().orEmpty()
        if (pkg == packageName) return

        if (event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            lastEventUptimeMs = SystemClock.uptimeMillis()
            handleViewClicked(event)
            return
        }

        val relevant = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED
        if (!relevant) return

        lastEventUptimeMs = SystemClock.uptimeMillis()
        val isWin = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        if (isWin && lastMatchedBounds != null) {
            // Instant highlight clear on window state change; re-resolve only after screen settles.
            val currentSig = activeAppRoots().firstOrNull()?.let { r ->
                "${r.packageName}|${r.className}"
            }.orEmpty()
            val gate = debouncer.evaluateTransitionGate(
                hasHighlight = true,
                currentSig = currentSig,
                lastHighlightSig = lastHighlightSignature,
                settled = isSettled(),
            )
            if (gate.clearInstant) {
                lastMatchedBounds = null
                overlayManager.hideHighlight()
                awaitingResettle = true
            }
        }
        if (debouncer.shouldProcess(pkg, isWin)) {
            if (!isTransitioningStep && !awaitingResettle) {
                updateOverlayFromLiveTree(allowSkipAhead = true)
            }
        }
        debouncer.scheduleTrailing(pkg, DEBOUNCE_REANCHOR_MS)?.let { (token, delayMs) ->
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
        if (now - lastStepAdvanceMs < 450L) return

        val pkg = event.packageName?.toString().orEmpty()
        val clickedSource = event.source
        if (pkg == "com.android.systemui" || clickedSource?.window?.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
            return
        }

        val idx = currentStep.coerceIn(0, steps.lastIndex)
        val spec = steps[idx]
        val wantedTokens = spec.labels.map { it.trim().lowercase() }.filter { it.isNotEmpty() }

        val clickRect = Rect()
        clickedSource?.getBoundsInScreen(clickRect)

        val clickedTexts = buildList {
            event.text.forEach { it?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() }?.let { s -> add(s.lowercase()) } }
            event.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it.lowercase()) }
            clickedSource?.let { collectSubtreeText(it, this) }
        }

        val clickedViewId = clickedSource?.viewIdResourceName.orEmpty().lowercase()
        val viewIdMatches = spec.viewIdHints.any { hint -> clickedViewId.contains(hint.lowercase()) }

        val textMatches = wantedTokens.isNotEmpty() && clickedTexts.any { ct ->
            wantedTokens.any { w -> ct.contains(w) || w.contains(ct) }
        }

        val tolerance = 24f * resources.displayMetrics.density
        val boundsMatch = lastMatchedBounds?.let { target ->
            !clickRect.isEmpty && RectF.intersects(
                RectF(clickRect),
                RectF(target.left - tolerance, target.top - tolerance, target.right + tolerance, target.bottom + tolerance),
            )
        } ?: false

        if (textMatches || viewIdMatches || boundsMatch) {
            onTargetTappedSuccess()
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
        lastScrollNoticeDir = OverlayManager.OffScreenDirection.NONE
        cancelStepTimers()

        if (lastMatchedBounds != null) {
            overlayManager.showSuccessTick {
                if (sessionActive) completeAdvanceAfterTick()
            }
        } else {
            mainHandler.postDelayed({
                if (sessionActive) completeAdvanceAfterTick()
            }, SUCCESS_TICK_MS)
        }
    }

    private fun completeAdvanceAfterTick() {
        isTransitioningStep = false
        lastMatchedBounds = null
        val hasNext = coordinator.advanceGuidedStep()
        if (hasNext && currentStep < steps.lastIndex) {
            currentStep++
            lastSpokenStepIndex = -1
            missingTargetStepIndex = -1
            recoveryTriggeredForStep = -1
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
        cancelStepTimers()
        recoveryNotice = null
        lastScrollNoticeDir = OverlayManager.OffScreenDirection.NONE
        lastMatchedBounds = null
        lastSpokenStepIndex = -1
        missingTargetStepIndex = -1
        recoveryTriggeredForStep = -1
        coordinator.goBackGuidedStep()
        currentStep = coordinator.guidedStepIndex.coerceIn(0, steps.lastIndex)
        updateOverlayFromLiveTree(allowSkipAhead = false)
        scheduleFollowUpScans()
    }

    private fun collectSubtreeText(node: AccessibilityNodeInfo, out: MutableList<String>) {
        node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it.lowercase()) }
        node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it.lowercase()) }
        for (i in 0 until minOf(node.childCount, 8)) {
            node.getChild(i)?.let { collectSubtreeText(it, out) }
        }
    }

    private fun scheduleFollowUpScans() {
        mainHandler.removeCallbacks(delayedRefreshRunnable)
        mainHandler.postDelayed(delayedRefreshRunnable, 350L)
        mainHandler.postDelayed({
            if (sessionActive && !isTransitioningStep) {
                updateOverlayFromLiveTree(allowSkipAhead = true)
            }
        }, 850L)
    }

    private fun activeAppRoots(): List<AccessibilityNodeInfo> {
        val ownPkg = packageName
        val roots = mutableListOf<AccessibilityNodeInfo>()
        val candidateWindows = windows
            .filter {
                (it.type == AccessibilityWindowInfo.TYPE_APPLICATION ||
                    it.type == AccessibilityWindowInfo.TYPE_SYSTEM) &&
                    it.root?.packageName?.toString() != ownPkg
            }
            .sortedWith(
                compareBy<AccessibilityWindowInfo> {
                    if (it.type == AccessibilityWindowInfo.TYPE_APPLICATION) 0 else 1
                }.thenByDescending { it.layer }
            )
        for (w in candidateWindows) {
            w.root?.let { roots.add(it) }
        }
        val active = rootInActiveWindow
        if (active != null && active.packageName?.toString() != ownPkg && roots.none { it == active }) {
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

    private fun matchesExpectedPackage(currentPkg: String, expectedPkg: String): Boolean {
        if (currentPkg == expectedPkg) return true
        if (expectedPkg == "com.whatsapp" && currentPkg == "com.whatsapp.w4b") return true
        return false
    }

    private fun updateOverlayFromLiveTree(allowSkipAhead: Boolean = true) {
        if (!sessionActive || steps.isEmpty() || !::overlayManager.isInitialized || isTransitioningStep) return
        var idx = currentStep.coerceIn(0, steps.lastIndex)
        val roots = activeAppRoots()
        val primaryRoot = roots.firstOrNull()
        val pkg = primaryRoot?.packageName?.toString().orEmpty()

        // Package-based auto-advance (e.g. Step 1 opens WhatsApp -> jump cleanly to Step 2)
        val expPkg = steps[idx].expectedPackage
        if (expPkg != null && matchesExpectedPackage(pkg, expPkg) && idx < steps.lastIndex) {
            currentStep = idx + 1
            idx = currentStep
            coordinator.jumpToGuidedStep(idx)
            lastStepAdvanceMs = System.currentTimeMillis()
            lastSpokenStepIndex = -1
            lastMatchedBounds = null
            recoveryNotice = null
            lastScrollNoticeDir = OverlayManager.OffScreenDirection.NONE
            missingTargetStepIndex = -1
            recoveryTriggeredForStep = -1
            cancelStepTimers()
            scheduleFollowUpScans()
        }

        var matchedBounds: RectF? = null
        var matchedLabel: String? = null
        var offScreenDirection = OverlayManager.OffScreenDirection.NONE
        var sensitiveHold = false
        var latestSnap: RedactedSnapshot? = null

        if (ScreenNormalizer.isDenyListedPackage(pkg)) sensitiveHold = true

        val dm = resources.displayMetrics
        val screenW = dm.widthPixels.toFloat().coerceAtLeast(1f)
        val screenH = dm.heightPixels.toFloat().coerceAtLeast(1f)
        val safeTopApprox = resources.getIdentifier("status_bar_height", "dimen", "android").let { resId ->
            if (resId > 0) resources.getDimensionPixelSize(resId).toFloat() else 24f * dm.density
        }
        val navHeightApprox = resources.getIdentifier("navigation_bar_height", "dimen", "android").let { resId ->
            if (resId > 0) resources.getDimensionPixelSize(resId).toFloat() else 0f
        }
        val safeBottomApprox = screenH - navHeightApprox

        if (!sensitiveHold && roots.isNotEmpty()) {
            for (root in roots) {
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
                    outNodes = rawNodes,
                    outRects = pxBoundsList,
                    offscreenNodes = offscreenRawNodes,
                    offscreenRects = offscreenRects,
                )

                val hasPassword = rawNodes.any { it.isPassword } || offscreenRawNodes.any { it.isPassword }
                val hasOtp = (rawNodes + offscreenRawNodes).any {
                    Redactor.isSensitiveOtpContext("${it.text.orEmpty()} ${it.desc.orEmpty()}")
                }
                if (hasPassword || hasOtp) {
                    sensitiveHold = true
                    break
                }

                val allowedLabels = steps[idx].labels.toSet()
                val snap = ScreenNormalizer.normalizeAndRedact(
                    snapshotId = "live_${System.currentTimeMillis()}",
                    packageName = root.packageName?.toString() ?: pkg,
                    windowClass = root.className?.toString(),
                    rawNodes = rawNodes,
                    allowedTargetLabels = allowedLabels,
                )
                if (snap != null && latestSnap == null) {
                    latestSnap = snap
                }
                if (snap != null) {
                    val matchCurrent = findBoundsForStep(steps[idx], snap, pxBoundsList)
                    if (matchCurrent != null) {
                        matchedBounds = matchCurrent.first
                        matchedLabel = matchCurrent.second
                        break
                    }
                    if (allowSkipAhead && idx + 1 < steps.size) {
                        val matchNext = findBoundsForStep(steps[idx + 1], snap, pxBoundsList)
                        if (matchNext != null) {
                            currentStep = idx + 1
                            idx = currentStep
                            coordinator.jumpToGuidedStep(idx)
                            lastStepAdvanceMs = System.currentTimeMillis()
                            lastSpokenStepIndex = -1
                            recoveryNotice = null
                            lastScrollNoticeDir = OverlayManager.OffScreenDirection.NONE
                            missingTargetStepIndex = -1
                            recoveryTriggeredForStep = -1
                            cancelStepTimers()
                            matchedBounds = matchNext.first
                            matchedLabel = matchNext.second
                            break
                        }
                    }
                }

                // Check if target exists off-screen in the scrollable hierarchy
                if (offscreenRawNodes.isNotEmpty()) {
                    val offSnap = ScreenNormalizer.normalizeAndRedact(
                        snapshotId = "off_${System.currentTimeMillis()}",
                        packageName = root.packageName?.toString() ?: pkg,
                        windowClass = root.className?.toString(),
                        rawNodes = offscreenRawNodes,
                    )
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
                }
            }
        }

        latestRedactedSnapshot = latestSnap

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
        if (!sensitiveHold && matchedBounds != null) {
            lastHighlightSignature = "${primaryRoot?.packageName}|${primaryRoot?.className}"
        }

        if (sensitiveHold) {
            coordinator.onSensitiveHold(true)
            cancelStepTimers()
            val holdText = GuidedStrings.sensitiveHold(language)
            if (!lastHoldSpoken) {
                lastHoldSpoken = true
                speakInLanguage(holdText)
            }
            overlayManager.showStep(
                stepIndex = idx + 1,
                stepTotal = steps.size,
                captionText = holdText,
                targetBoundsPx = null,
                language = language,
                isHold = true,
                onRepeat = { speakInLanguage(holdText) },
                onBack = {},
                onStop = { stopGuidance() },
            )
            return
        } else {
            lastHoldSpoken = false
            coordinator.onSensitiveHold(false)
        }

        val currentStepSpec = steps[idx]

        // Manage missing target (3s) & off-screen & idle (15s) timers
        if (matchedBounds != null) {
            coordinator.onTargetFound()
            mainHandler.removeCallbacks(missingTargetRunnable)
            missingTargetStepIndex = -1
            if (recoveryTriggeredForStep == idx && recoveryNotice == GuidedStrings.targetMissing(language)) {
                recoveryNotice = null
            }
            lastScrollNoticeDir = OverlayManager.OffScreenDirection.NONE
            scheduleIdle15sIfNeeded()
        } else if (offScreenDirection != OverlayManager.OffScreenDirection.NONE) {
            mainHandler.removeCallbacks(missingTargetRunnable)
            missingTargetStepIndex = -1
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

        val callout = matchedLabel?.let { GuidedStrings.tapCallout(language, it) } ?: currentStepSpec.caption
        val (kbVisible, kbTopPx) = detectKeyboardBounds()

        if (cardVisible) {
            overlayManager.showStep(
                stepIndex = idx + 1,
                stepTotal = steps.size,
                captionText = currentStepSpec.caption,
                targetBoundsPx = matchedBounds,
                targetCalloutText = callout,
                language = language,
                noticeText = recoveryNotice,
                isHold = false,
                offScreenDirection = offScreenDirection,
                strongPulse = coordinator.strongPulseActive,
                keyboardVisible = kbVisible,
                keyboardTopPx = kbTopPx,
                onRepeat = { speakInLanguage(currentStepSpec.speechText) },
                onBack = { goBackOneStep() },
                onStop = { stopGuidance() },
            )
        } else {
            if (matchedBounds == null && offScreenDirection == OverlayManager.OffScreenDirection.NONE) {
                overlayManager.hideHighlight()
            }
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
        if (recoveryTriggeredForStep == idx) return
        recoveryTriggeredForStep = idx

        coordinator.onTargetMissing()
        val missingText = GuidedStrings.targetMissing(language)
        recoveryNotice = missingText
        speakInLanguage(missingText)
        updateOverlayFromLiveTree(allowSkipAhead = false)

        val client = backendClient
        val sessId = backendSessionId
        val snap = latestRedactedSnapshot
        val stepSpec = steps[idx]
        if (client != null && sessId != null && snap != null) {
            recoveryJob?.cancel()
            recoveryJob = serviceScope.launch {
                val directive = runCatching {
                    client.recoverMissingTarget(
                        sessionId = sessId,
                        eventSeq = ++backendEventSeq,
                        snapshot = snap,
                        stepId = stepSpec.stepId,
                        expectedPackage = stepSpec.expectedPackage,
                        language = language,
                    )
                }.getOrNull()
                if (!sessionActive || isTransitioningStep || currentStep != idx) return@launch
                if (directive != null && directive.captionText.isNotBlank() && language == "en") {
                    recoveryNotice = directive.captionText
                    updateOverlayFromLiveTree(allowSkipAhead = false)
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
        val candidate = snap.elements.withIndex().firstOrNull { (_, el) ->
            el.visible &&
                el.clickable &&
                el.region == "top_right" &&
                (
                    el.viewId?.contains("overflow", ignoreCase = true) == true ||
                        el.viewId?.contains("menu", ignoreCase = true) == true ||
                        el.role in setOf("image_button", "button", "image")
                    )
        } ?: return null
        val rect = pxBoundsList.getOrNull(candidate.index) ?: return null
        return rect to (candidate.value.contentDesc ?: candidate.value.text ?: "More options")
    }

    private fun collectNodes(
        node: AccessibilityNodeInfo,
        screenW: Float,
        screenH: Float,
        safeTop: Float,
        safeBottom: Float,
        clickableAncestorRect: Rect?,
        outNodes: MutableList<ScreenNormalizer.RawNode>,
        outRects: MutableList<RectF>,
        offscreenNodes: MutableList<ScreenNormalizer.RawNode>,
        offscreenRects: MutableList<RectF>,
    ) {
        val visible = node.isVisibleToUser
        val rect = Rect()
        node.getBoundsInScreen(rect)

        val selfClickable = node.isClickable
        val nextClickableRect = if (selfClickable && !rect.isEmpty) rect else clickableAncestorRect
        val isTappable = selfClickable || clickableAncestorRect != null

        val rawHint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            node.hintText?.toString()
        } else {
            null
        }
        val text = ScreenNormalizer.resolveNodeText(node.text?.toString(), rawHint)
        val desc = node.contentDescription?.toString()
        val viewId = node.viewIdResourceName
        val isOverflowHint = viewId?.contains("overflow", ignoreCase = true) == true
        val meaningful = !text.isNullOrBlank() || !desc.isNullOrBlank() || selfClickable || isOverflowHint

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
                clickable = isTappable,
                checked = node.isChecked,
                visible = true,
                isPassword = node.isPassword,
            )
            val inVisibleVerticalBand = visible && drawRect.bottom > safeTop && drawRect.top < safeBottom
            if (inVisibleVerticalBand) {
                outNodes.add(raw)
                outRects.add(RectF(drawRect))
            } else {
                offscreenNodes.add(raw)
                offscreenRects.add(RectF(drawRect))
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectNodes(
                node = child,
                screenW = screenW,
                screenH = screenH,
                safeTop = safeTop,
                safeBottom = safeBottom,
                clickableAncestorRect = nextClickableRect,
                outNodes = outNodes,
                outRects = outRects,
                offscreenNodes = offscreenNodes,
                offscreenRects = offscreenRects,
            )
        }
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
