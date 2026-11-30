package ai.saarthi.session

import ai.saarthi.net.model.StepAction
import ai.saarthi.net.model.TargetSpecDto
import ai.saarthi.resolve.BackNavigation
import ai.saarthi.resolve.ClickAttributor.Attribution
import ai.saarthi.resolve.ClickAttributor.ClickRecord
import ai.saarthi.resolve.EscalationLadder
import ai.saarthi.resolve.GuidanceConfig
import ai.saarthi.resolve.GuidanceStepNavigator.StepSpec
import ai.saarthi.resolve.HysteresisGate
import ai.saarthi.resolve.LocalNavGraph
import ai.saarthi.resolve.PathVerifier
import ai.saarthi.resolve.PathVerifier.Verdict
import ai.saarthi.resolve.PostContext
import ai.saarthi.resolve.PostSpec
import ai.saarthi.resolve.StepResolver
import ai.saarthi.screen.ScreenSnapshot

/**
 * Pure orchestration of a guided session (Guidance Engine v2, Phases 5, 6 and 10). The service feeds
 * it settled snapshots and timers; it answers with [Decision]s whose [Effect]s the service renders
 * (overlay, speech, intents, backend). No Android types, so every edge case is replay-testable.
 */
class GuidanceSessionController(
    initialSteps: List<StepSpec>,
    private val goalPost: PostSpec? = null,
    planPackage: String? = null,
    private var navGraph: LocalNavGraph? = null,
    private val navMode: () -> BackNavigation.NavMode = { BackNavigation.NavMode.UNKNOWN },
    val stateMachine: GuidanceStateMachine = GuidanceStateMachine(),
    private val oem: String? = null,
    private val uiTimeoutFactor: Float = 1.0f,
) {
    enum class Msg {
        LOADING_WAIT, DIFFERENT_BUTTON, DIFFERENT_SWITCH, TAP_INSIDE_BOX, UNEXPECTED_DIALOG, TAP_OUTSIDE,
        OFF_APP_PAUSED, RESUMED, KEYBOARD_HINT, SCROLL_DOWN, SCROLL_UP, SCROLL_BACK, DISABLED_TARGET, POSITION_CUE,
        IDLE_REPEAT, EXPLAIN_AGAIN, RESTART_OFFER, CANT_FIND, REROUTE, WRONG_SCREEN_BACK, GESTURE_BACK,
        INTERSTITIAL, SLOW_MODE, OVERFLOW_MENU, APP_NOT_INSTALLED, APP_VERSION_UNSUPPORTED,
    }

    sealed class Effect {
        /** Move to step [index]; speak its instruction when [announce]. */
        data class GoToStep(val index: Int, val announce: Boolean = true) : Effect()
        data class Say(val msg: Msg, val arg: String? = null) : Effect()
        /** Highlight the Back / close / outside target (never press it). */
        data class ShowBack(val target: BackNavigation.BackTarget, val msg: Msg) : Effect()
        data class ScrollHint(val down: Boolean) : Effect()
        /** Re-pulse the ring bigger (idle / tapped outside the box). */
        data object RePulse : Effect()
        data object Complete : Effect()
        data object PauseOffApp : Effect()
        data object ResumeFromPause : Effect()
        /** Ask the backend for a new plan from a redacted snapshot (the only network call). */
        data object RequestReplan : Effect()
        data object RequestVision : Effect()
        /** Evaluate again after one more settle (ladder rung 1). */
        data object RequestResettle : Effect()
        data object OfferRestart : Effect()
        /** Relaunch the app (or closest Settings intent) and re-anchor at step 0. */
        data object Restart : Effect()
        data object EnterSlowMode : Effect()
        /** Row 3 divergence: correct tap, unexpected screen, next step's target found. For the KB review queue. */
        data class RecordDivergence(val stepIndex: Int) : Effect()
        data object ClearRecovery : Effect()
    }

    data class Decision(
        val verdict: Verdict? = null,
        val effects: List<Effect> = emptyList(),
        /** Ask the service to evaluate again at this time even without events (off-app grace). */
        val recheckAtMs: Long? = null,
        val presences: List<PathVerifier.Presence> = emptyList(),
    )

    private val steps = initialSteps.toMutableList()
    val currentSteps: List<StepSpec> get() = steps

    var index: Int = 0
        private set

    var recoveries: Int = 0
        private set
    var slowMode: Boolean = false
        private set
    private var restartOffered = false
    private var backAttempts = 0
    private var offAppSinceMs: Long? = null
    private var paused = false
    private var inRecovery = false
    private var lastIdleStage = 0
    private var lastActivityMs = 0L
    private val gate = HysteresisGate()
    val ladder = EscalationLadder()
    val metrics = GuidanceMetrics()
    private val saidOncePerStep = HashSet<Msg>()
    private var lastClockMs = 0L
    private var progressMade = false
    private var lastSettledSnap: ScreenSnapshot? = null

    /** Short memory: screen each step started on, and which steps the user completed by tapping. */
    private val stepScreens = mutableMapOf<Int, Set<String>>()

    data class ProgressEntry(val stepIndex: Int, val clickKind: String, val atMs: Long)

    private val progressLog = ArrayDeque<ProgressEntry>()

    /** Completed steps in order (most recent last), capped; exposed for diagnostics/telemetry. */
    val progress: List<ProgressEntry> get() = progressLog.toList()

    private fun rememberCompleted(stepIndex: Int, clickKind: String, nowMs: Long) {
        progressLog.addLast(ProgressEntry(stepIndex, clickKind, nowMs))
        while (progressLog.size > MAX_PROGRESS_ENTRIES) progressLog.removeFirst()
    }
    private var userPinnedStepOnCurrentScreen = false
    private val allowedPackages: Set<String> = buildSet {
        planPackage?.takeIf { it.isNotBlank() }?.let(::add)
        initialSteps.forEach { s ->
            s.pre?.packageName?.let(::add)
            s.expectedPackage?.let(::add)
            s.target?.packageName?.let(::add)
        }
    }

    val currentStep: StepSpec? get() = steps.getOrNull(index)

    fun start(startIndex: Int, nowMs: Long) {
        index = startIndex.coerceIn(0, (steps.size - 1).coerceAtLeast(0))
        lastActivityMs = nowMs
        lastClockMs = nowMs
        metrics.onStepEntered()
        stateMachine.transition(GuidanceState.Launching, "start", index)
        stateMachine.transition(GuidanceState.Locating, "start", index)
    }

    fun setNavGraph(graph: LocalNavGraph?) {
        navGraph = graph?.takeIf { !it.isEmpty }
    }

    /** User pressed Next/Back on the card: the user is in charge, keep the controller in sync. */
    fun onUserJump(to: Int, nowMs: Long) {
        userPinnedStepOnCurrentScreen = true
        inRecovery = false
        moveTo(to.coerceIn(0, steps.lastIndex), "user_jump")
        lastActivityMs = nowMs
    }

    fun onEventActivity(nowMs: Long) {
        lastActivityMs = nowMs
        lastIdleStage = 0
        if (stateMachine.state == GuidanceState.Guiding || stateMachine.state == GuidanceState.Hold) {
            stateMachine.transition(GuidanceState.Settling, "event", index)
        }
    }

    fun onLoading(slow: Boolean): Decision {
        stateMachine.transition(GuidanceState.WaitingLoading, if (slow) "slow_loading" else "loading", index)
        return Decision(effects = if (slow) listOf(Effect.Say(Msg.LOADING_WAIT)) else emptyList())
    }

    fun onSettled(snap: ScreenSnapshot, click: ClickRecord?, nowMs: Long, postContext: PostContext = PostContext()): Decision {
        if (steps.isEmpty() || stateMachine.state.isTerminal) return Decision()
        if (paused && snap.packageName.isBlank()) {
            // Own window filtered out while user is on Saarthi/launcher overlay: keep paused until target app returns.
            return Decision(Verdict.Hold)
        }
        stateMachine.transition(GuidanceState.Verifying, "settled", index)
        val attribution = click?.takeIf { it.isFresh(nowMs) }?.attribution ?: Attribution.None
        val prevSnap = lastSettledSnap
        // First settled screen of the current step = the screen this step starts on.
        if (!stepScreens.containsKey(index)) stepScreens[index] = snap.interactiveFingerprint()
        val screenChangedFromPrev = prevSnap != null && (
            prevSnap.packageName != snap.packageName ||
                ai.saarthi.screen.SignatureScorer.jaccard(prevSnap.interactiveFingerprint(), snap.interactiveFingerprint()) < 0.85f
            )
        if (userPinnedStepOnCurrentScreen && (attribution != Attribution.None || screenChangedFromPrev)) {
            userPinnedStepOnCurrentScreen = false
        }
        val result = PathVerifier.verify(
            PathVerifier.Input(
                steps = steps,
                currentIndex = index,
                snap = snap,
                click = attribution,
                goalPost = goalPost,
                allowedPackages = allowedPackages,
                navGraph = navGraph,
                postContext = postContext,
                oem = oem,
                prevScreenFingerprint = prevSnap?.interactiveFingerprint(),
                prevPackage = prevSnap?.packageName,
                prevActivity = prevSnap?.activityClass,
                userPinnedStep = userPinnedStepOnCurrentScreen,
                stepScreens = stepScreens.toMap(),
            ),
        )
        val verdict = result.verdict
        val scores = result.presences.sortedByDescending { it.score }.take(TOP_SCORES).map { it.stepIndex to it.score }
        val clickKind = attribution::class.simpleName.orEmpty()

        if (verdict is Verdict.OffApp) {
            lastSettledSnap = snap
            return handleOffApp(verdict, nowMs, result)
        }
        val resumed = if (paused) {
            paused = false
            offAppSinceMs = null
            listOf(Effect.ResumeFromPause)
        } else {
            offAppSinceMs = null
            emptyList()
        }

        // A wrong tap backs any wrong verdict; a correct tap that led somewhere unexpected backs REPLANNING (row 3).
        val backed = attribution is Attribution.TapOther || (verdict == Verdict.Replanning && attribution == Attribution.TapTarget)
        if (verdict.isWrong && !gate.admit(verdict, backedByWrongTap = backed)) {
            lastSettledSnap = snap
            stateMachine.transition(GuidanceState.Hold, "hysteresis:${verdict.kind}", index, scores, clickKind)
            return Decision(verdict, resumed, presences = result.presences)
        }
        if (!verdict.isWrong) gate.admit(verdict, false)
        lastClockMs = nowMs
        lastSettledSnap = snap
        metrics.onVerdict(verdict, nowMs)

        val effects = resumed + effectsFor(verdict, snap, attribution, scores, clickKind) + keyboardHint(snap)
        return Decision(verdict, effects, presences = result.presences)
    }

    fun onRecoveryClickObserved() {
        metrics.onRecoveryClickDispatched()
    }

    private fun handleOffApp(verdict: Verdict.OffApp, nowMs: Long, result: PathVerifier.Result): Decision {
        val since = offAppSinceMs ?: nowMs.also { offAppSinceMs = it }
        if (paused) return Decision(verdict, presences = result.presences)
        if (nowMs - since < GuidanceConfig.OFF_APP_GRACE_MS) {
            stateMachine.transition(GuidanceState.Hold, "offapp_grace", index)
            return Decision(verdict, recheckAtMs = since + GuidanceConfig.OFF_APP_GRACE_MS, presences = result.presences)
        }
        paused = true
        stateMachine.transition(GuidanceState.PausedOffApp, "offapp", index)
        return Decision(verdict, listOf(Effect.PauseOffApp, Effect.Say(Msg.OFF_APP_PAUSED)), presences = result.presences)
    }

    private fun effectsFor(
        verdict: Verdict,
        snap: ScreenSnapshot,
        click: Attribution,
        scores: List<Pair<Int, Float>>,
        clickKind: String,
    ): List<Effect> = when (verdict) {
        is Verdict.Advance -> {
            progressMade = true
            rememberCompleted(index, clickKind, lastClockMs)
            moveTo(verdict.to, if (verdict.divergent) "advance_divergent" else "advance", scores, clickKind)
            listOfNotNull(Effect.ClearRecovery, Effect.GoToStep(index), if (verdict.divergent) Effect.RecordDivergence(index - 1) else null)
        }
        is Verdict.SkipAhead -> {
            progressMade = true
            moveTo(verdict.to, "skip_ahead", scores, clickKind)
            listOf(Effect.ClearRecovery, Effect.GoToStep(index))
        }
        is Verdict.Reanchor -> {
            moveTo(verdict.to, "reanchor", scores, clickKind)
            listOf(Effect.ClearRecovery, Effect.GoToStep(index))
        }
        is Verdict.StillHere -> {
            backAttempts = 0
            stateMachine.transition(GuidanceState.Guiding, "still_here", index, scores, clickKind)
            if (click is Attribution.TapOther) {
                val msg = if (currentStep?.action == StepAction.TOGGLE) Msg.DIFFERENT_SWITCH else Msg.DIFFERENT_BUTTON
                listOf(Effect.Say(msg))
            } else if (inRecovery) {
                inRecovery = false
                listOf(Effect.ClearRecovery)
            } else {
                emptyList()
            }
        }
        is Verdict.ExpectedDialog -> {
            stateMachine.transition(GuidanceState.DialogHandling, "expected_dialog", index, scores, clickKind)
            emptyList()
        }
        Verdict.Hold -> {
            stateMachine.transition(GuidanceState.Hold, "ambiguous", index, scores, clickKind)
            emptyList()
        }
        Verdict.Completed -> {
            stateMachine.transition(GuidanceState.Completed, "goal_post", index, scores, clickKind)
            listOf(Effect.ClearRecovery, Effect.Complete)
        }
        Verdict.UnexpectedDialog -> {
            stateMachine.transition(GuidanceState.DialogHandling, "unexpected_dialog", index, scores, clickKind)
            val target = BackNavigation.resolveBackTarget(snap, navMode(), currentStep?.labels.orEmpty())
            val msg = if (target is BackNavigation.BackTarget.TapOutside) Msg.TAP_OUTSIDE else Msg.UNEXPECTED_DIALOG
            recovery(listOf(Effect.ShowBack(target, msg)))
        }
        is Verdict.Reroute -> {
            stateMachine.transition(GuidanceState.Reroute, "reroute:${verdict.edges.size}", index, scores, clickKind)
            insertRoute(verdict)
            recovery(listOf(Effect.Say(Msg.REROUTE), Effect.GoToStep(index)))
        }
        is Verdict.RecoverBack -> backRecovery(snap, verdict.reason, scores, clickKind)
        Verdict.UnknownScreen -> {
            if (!progressMade && click !is Attribution.TapOther && looksLikeInterstitial(snap)) {
                // Login / onboarding / "what's new" before step 1: let the user finish it.
                stateMachine.transition(GuidanceState.Hold, "interstitial", index, scores, clickKind)
                listOf(Effect.Say(Msg.INTERSTITIAL))
            } else if (!progressMade && click !is Attribution.TapOther) {
                // A normal, busy app screen we have no signature for (e.g. a home screen with
                // tabs): keep guiding with the step caption instead of a false "welcome" hold.
                stateMachine.transition(GuidanceState.Guiding, "unknown_home", index, scores, clickKind)
                emptyList()
            } else {
                backAttempts += 1
                if (backAttempts > GuidanceConfig.MAX_BACK_RECOVERY_ATTEMPTS) {
                    backAttempts = 0
                    stateMachine.transition(GuidanceState.Replanning, "unknown_after_back", index, scores, clickKind)
                    recovery(listOf(Effect.RequestReplan))
                } else {
                    backRecovery(snap, "unknown_screen", scores, clickKind)
                }
            }
        }
        Verdict.Replanning -> {
            stateMachine.transition(GuidanceState.Replanning, "replan", index, scores, clickKind)
            recovery(listOf(Effect.RequestReplan))
        }
        is Verdict.OffApp -> emptyList()
    }

    /**
     * True when the screen looks like onboarding / login / "what's new": few interactive
     * controls, or a prominent continue/agree/skip/update call to action. A busy app screen
     * (lists, tabs) is never treated as an interstitial.
     */
    private fun looksLikeInterstitial(snap: ScreenSnapshot): Boolean {
        val visible = snap.nodes.filter { it.visible }
        val interactive = visible.count { it.isInteractive }
        if (interactive <= INTERSTITIAL_MAX_INTERACTIVE) return true
        if (interactive >= INTERSTITIAL_BUSY_SCREEN) return false
        return visible.any { n ->
            val t = (n.text ?: n.desc).orEmpty().trim().lowercase()
            n.clickable && INTERSTITIAL_CTA.any { t == it || t.startsWith("$it ") }
        }
    }

    private fun backRecovery(snap: ScreenSnapshot, reason: String, scores: List<Pair<Int, Float>>, clickKind: String): List<Effect> {
        stateMachine.transition(GuidanceState.RecoverBack, reason, index, scores, clickKind)
        val target = BackNavigation.resolveBackTarget(snap, navMode(), currentStep?.labels.orEmpty())
        val msg = when (target) {
            BackNavigation.BackTarget.GestureHint -> Msg.GESTURE_BACK
            is BackNavigation.BackTarget.TapOutside -> Msg.TAP_OUTSIDE
            else -> Msg.WRONG_SCREEN_BACK
        }
        return recovery(listOf(Effect.ShowBack(target, msg)))
    }

    /** Counts a recovery and adds slow-mode (3) / restart-offer (5) escalation. */
    private fun recovery(effects: List<Effect>): List<Effect> {
        inRecovery = true
        recoveries += 1
        metrics.onRecoveryCounted(lastClockMs)
        val extra = ArrayList<Effect>()
        if (!slowMode && recoveries >= GuidanceConfig.SLOW_MODE_RECOVERY_THRESHOLD) {
            slowMode = true
            extra.add(Effect.EnterSlowMode)
        }
        if (!restartOffered && recoveries >= GuidanceConfig.RESTART_OFFER_RECOVERY_THRESHOLD) {
            restartOffered = true
            extra.add(Effect.OfferRestart)
        }
        return effects + extra
    }

    /** User accepted "start again": relaunch and re-anchor at the first step. */
    fun onRestartAccepted(): List<Effect> {
        moveTo(0, "restart")
        backAttempts = 0
        gate.reset()
        return listOf(Effect.ClearRecovery, Effect.Restart, Effect.GoToStep(0))
    }

    private fun insertRoute(verdict: Verdict.Reroute) {
        stepScreens.clear() // indices shift after inserting route steps
        val routeSteps = verdict.edges.mapIndexed { k, e ->
            val label = e.target.labels.firstOrNull() ?: e.target.textAny.firstOrNull() ?: e.target.descAny.firstOrNull() ?: ""
            StepSpec(
                stepId = "reroute_${index}_$k",
                caption = e.instructions["en"] ?: "Tap $label",
                speechText = e.instructions["en"] ?: "Tap $label",
                labels = e.target.labels.ifEmpty { e.target.textAny + e.target.descAny },
                viewIdHints = e.target.viewIdHints,
                roles = e.target.roles,
                regionHint = e.target.regionHint,
                target = e.target,
                action = e.action,
                instructions = e.instructions,
            )
        }
        steps.addAll(index, routeSteps)
    }

    /** Target-not-found ladder (Phase 8): one rung per call. */
    fun onTargetMissing(ctx: EscalationLadder.Context): List<Effect> {
        stateMachine.transition(GuidanceState.NotFound, "target_missing", index)
        val rung = ladder.next(ctx)
        metrics.onLadderRung(rung)
        stateMachine.transition(GuidanceState.Escalating, "ladder:${rung.name}", index)
        return when (rung) {
            EscalationLadder.Rung.RESETTLE -> listOf(Effect.RequestResettle)
            EscalationLadder.Rung.SCROLL_HINT -> {
                stateMachine.transition(GuidanceState.ScrollHint, "scroll_hint", index)
                val down = currentStep?.target?.scrollHint != ai.saarthi.net.model.ScrollHint.UP
                listOf(Effect.ScrollHint(down), Effect.Say(if (down) Msg.SCROLL_DOWN else Msg.SCROLL_UP))
            }
            EscalationLadder.Rung.OVERFLOW_MENU -> listOf(Effect.Say(Msg.OVERFLOW_MENU))
            EscalationLadder.Rung.REPLAN -> recovery(listOf(Effect.RequestReplan))
            EscalationLadder.Rung.VISION -> listOf(Effect.RequestVision)
            EscalationLadder.Rung.HONEST_FAILURE -> recovery(listOf(Effect.Say(Msg.CANT_FIND), Effect.Restart, Effect.GoToStep(0)))
                .also { moveTo(0, "honest_failure") }
        }
    }

    /** Called whenever the target was found and drawn: resets the ladder and adds one-time cues. */
    fun onTargetResolved(resolution: StepResolver.Resolution, positionCue: String?): List<Effect> {
        ladder.reset()
        if (stateMachine.state != GuidanceState.Guiding) stateMachine.transition(GuidanceState.Guiding, "target_found", index)
        val out = ArrayList<Effect>()
        if (resolution.disabled && saidOncePerStep.add(Msg.DISABLED_TARGET)) {
            out.add(Effect.Say(Msg.DISABLED_TARGET, currentStep?.disabledHint?.values?.firstOrNull()))
        }
        if (resolution.confidence == StepResolver.Confidence.LOW && positionCue != null && saidOncePerStep.add(Msg.POSITION_CUE)) {
            out.add(Effect.Say(Msg.POSITION_CUE, positionCue))
        }
        return out
    }

    /** Restores step index & recovery count after an Android process kill mid-guide. */
    fun restoreProgress(savedStepIndex: Int, savedRecoveries: Int) {
        recoveries = savedRecoveries.coerceAtLeast(0)
        slowMode = recoveries >= GuidanceConfig.SLOW_MODE_RECOVERY_THRESHOLD
        restartOffered = recoveries >= GuidanceConfig.RESTART_OFFER_RECOVERY_THRESHOLD
        if (steps.isNotEmpty()) {
            index = savedStepIndex.coerceIn(0, steps.lastIndex)
            progressMade = index > 0
            stateMachine.transition(GuidanceState.Locating, "restore_process_death", index)
        }
    }

    /** Idle stages (row 22): re-speak at idle_1, bigger pulse + "explain again?" at idle_2. Returns next check time. */
    fun onIdleCheck(nowMs: Long): Pair<List<Effect>, Long?> {
        if (stateMachine.state.isTerminal || paused) return emptyList<Effect>() to null
        val slowFactor = if (slowMode) GuidanceConfig.SLOW_MODE_IDLE_FACTOR else 1f
        val factor = maxOf(slowFactor, uiTimeoutFactor.coerceIn(1f, 2.5f))
        val idle1 = (GuidanceConfig.IDLE_STAGE_1_MS * factor).toLong()
        val idle2 = (GuidanceConfig.IDLE_STAGE_2_MS * factor).toLong()
        val idleFor = nowMs - lastActivityMs
        return when {
            lastIdleStage < 1 && idleFor >= idle1 -> {
                lastIdleStage = 1
                listOf<Effect>(Effect.Say(Msg.IDLE_REPEAT), Effect.RePulse) to lastActivityMs + idle2
            }
            lastIdleStage < 2 && idleFor >= idle2 -> {
                lastIdleStage = 2
                listOf<Effect>(Effect.RePulse, Effect.Say(Msg.EXPLAIN_AGAIN)) to null
            }
            lastIdleStage < 1 -> emptyList<Effect>() to lastActivityMs + idle1
            lastIdleStage < 2 -> emptyList<Effect>() to lastActivityMs + idle2
            else -> emptyList<Effect>() to null
        }
    }

    fun onStop() {
        stateMachine.transition(GuidanceState.Aborted, "user_stop", index)
    }

    private fun keyboardHint(snap: ScreenSnapshot): List<Effect> {
        val step = currentStep ?: return emptyList()
        if (!snap.imeVisible || step.action == StepAction.TYPE_TEXT) return emptyList()
        return if (saidOncePerStep.add(Msg.KEYBOARD_HINT)) listOf(Effect.Say(Msg.KEYBOARD_HINT)) else emptyList()
    }

    private fun moveTo(to: Int, reason: String, scores: List<Pair<Int, Float>> = emptyList(), clickKind: String = "NONE") {
        if (to != index) saidOncePerStep.clear()
        index = to.coerceIn(0, (steps.size - 1).coerceAtLeast(0))
        backAttempts = 0
        ladder.reset()
        gate.reset()
        stateMachine.transition(GuidanceState.Guiding, reason, index, scores, clickKind)
    }

    /** Target spec for the current step (v2 target, or one built from legacy fields). */
    fun currentTarget(): TargetSpecDto? = currentStep?.let(PathVerifier::targetOf)

    companion object {
        private const val MAX_PROGRESS_ENTRIES = 20
        const val TOP_SCORES = 3

        /** Scales idle/settle waits from Android `accessibility_interactive_ui_timeout_ms`. */
        fun computeUiTimeoutFactor(recommendedTimeoutMs: Int): Float =
            if (recommendedTimeoutMs <= GuidanceConfig.IDLE_STAGE_1_MS.toInt()) {
                1.0f
            } else {
                (recommendedTimeoutMs.toFloat() / GuidanceConfig.IDLE_STAGE_1_MS.toFloat()).coerceIn(1.0f, 2.5f)
            }
    }
}

private const val INTERSTITIAL_MAX_INTERACTIVE = 4
private const val INTERSTITIAL_BUSY_SCREEN = 12
private val INTERSTITIAL_CTA = listOf(
    "continue", "agree", "agree and continue", "accept", "skip", "get started",
    "not now", "update", "sign in", "log in", "next", "ok", "got it",
)
