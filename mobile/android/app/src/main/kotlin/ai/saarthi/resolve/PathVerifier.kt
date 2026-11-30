package ai.saarthi.resolve

import ai.saarthi.net.model.NavGraphEdgeDto
import ai.saarthi.net.model.TargetSpecDto
import ai.saarthi.resolve.ClickAttributor.Attribution
import ai.saarthi.screen.ScreenSnapshot
import ai.saarthi.screen.SignatureScorer

/**
 * Position-on-path verification (Guidance Engine v2, Phase 5). On every settled screen it works
 * out *where on the path* the user is, instead of only asking "is this the current step?".
 * Pure: no Android types, no clocks, no side effects.
 */
object PathVerifier {

    sealed class Verdict {
        /** Wrong verdicts need hysteresis before they reach the user. */
        open val isWrong: Boolean = false
        val kind: String get() = this::class.simpleName.orEmpty()

        data class Advance(val to: Int, val divergent: Boolean = false) : Verdict()
        data class SkipAhead(val to: Int) : Verdict()
        data class Reanchor(val to: Int) : Verdict()
        data class StillHere(val click: Attribution) : Verdict()
        data class ExpectedDialog(val stepIndex: Int) : Verdict()
        data object Hold : Verdict()
        data object Completed : Verdict()

        data class Reroute(val edges: List<NavGraphEdgeDto>) : Verdict() { override val isWrong = true }
        data class RecoverBack(val reason: String) : Verdict() { override val isWrong = true }
        data object UnexpectedDialog : Verdict() { override val isWrong = true }
        data class OffApp(val actualPackage: String) : Verdict() { override val isWrong = true }
        data object UnknownScreen : Verdict() { override val isWrong = true }
        data object Replanning : Verdict() { override val isWrong = true }
    }

    data class Input(
        val steps: List<GuidanceStepNavigator.StepSpec>,
        val currentIndex: Int,
        val snap: ScreenSnapshot,
        val click: Attribution = Attribution.None,
        val goalPost: PostSpec? = null,
        /** Plan package plus every step's pre-screen package (e.g. the launcher for "open Settings"). */
        val allowedPackages: Set<String>,
        val navGraph: LocalNavGraph? = null,
        val postContext: PostContext = PostContext(),
        val oem: String? = null,
        val prevScreenFingerprint: Set<String>? = null,
        val prevPackage: String? = null,
        val prevActivity: String? = null,
        val userPinnedStep: Boolean = false,
        /** Short memory: interactive fingerprint of the screen each visited step started on. */
        val stepScreens: Map<Int, Set<String>> = emptyMap(),
    )

    data class Presence(val stepIndex: Int, val score: Float, val band: SignatureScorer.Band, val breakdown: Map<String, Float>)

    data class Result(val verdict: Verdict, val presences: List<Presence>)

    private fun movedToNextStep(input: Input, cur: GuidanceStepNavigator.StepSpec, next: GuidanceStepNavigator.StepSpec, snap: ScreenSnapshot): Boolean {
        if (targetOf(next).labels.none { it.isNotBlank() }) return false
        if (!StepResolver.resolveOnSnapshot(targetOf(next), snap, input.oem).isFound) return false
        val curStill = StepResolver.resolveOnSnapshot(targetOf(cur), snap, input.oem).isFound
        val changed = (input.prevPackage != null && input.prevPackage != snap.packageName) ||
            (input.prevScreenFingerprint != null && input.prevScreenFingerprint.isNotEmpty() &&
                SignatureScorer.jaccard(input.prevScreenFingerprint, snap.interactiveFingerprint()) < 0.85f)
        return !curStill && changed
    }

    /** Screen changed since the tap and the tapped control is no longer on screen. */
    private fun tappedAndLeft(input: Input, cur: GuidanceStepNavigator.StepSpec, snap: ScreenSnapshot): Boolean {
        val prevFp = input.prevScreenFingerprint
        val similarity = if (prevFp != null && prevFp.isNotEmpty()) {
            SignatureScorer.jaccard(prevFp, snap.interactiveFingerprint())
        } else {
            1f
        }
        // A new activity/package or a mostly different layout is a new screen: done, even if a
        // similar word shows up there ("Call" -> "New call link").
        val newScreen = (input.prevPackage != null && input.prevPackage != snap.packageName) ||
            (!input.prevActivity.isNullOrBlank() && !snap.activityClass.isNullOrBlank() &&
                input.prevActivity != snap.activityClass) ||
            similarity < SCREEN_REPLACED_JACCARD
        if (newScreen) return true
        if (similarity >= SCREEN_CHANGED_JACCARD) return false
        if (targetOf(cur).labels.none { it.isNotBlank() }) return true // pick-a-row steps
        return !StepResolver.resolveOnSnapshot(targetOf(cur), snap, input.oem).isFound
    }

    private const val SCREEN_CHANGED_JACCARD = 0.85f
    private const val SAME_SCREEN_AS_MEMORY_JACCARD = 0.8f

    /**
     * Going back to completed step [j] needs evidence: the screen must be the one we actually saw
     * when step [j] started. Without memory of that screen, a look-alike screen is not enough.
     */
    private fun wasReallyBackOn(input: Input, j: Int, snap: ScreenSnapshot): Boolean {
        val seen = input.stepScreens[j] ?: return true // never visited (plan started later): trust the match
        return SignatureScorer.jaccard(seen, snap.interactiveFingerprint()) >= SAME_SCREEN_AS_MEMORY_JACCARD
    }
    private const val SCREEN_REPLACED_JACCARD = 0.5f

    fun verify(input: Input): Result {
        val steps = input.steps
        val snap = input.snap
        if (steps.isEmpty()) return Result(Verdict.Hold, emptyList())
        val i = input.currentIndex.coerceIn(0, steps.lastIndex)
        if (snap.packageName.isBlank()) return Result(Verdict.Hold, emptyList())

        if (input.allowedPackages.none { SignatureScorer.packageMatches(snap.packageName, it) }) {
            return Result(Verdict.OffApp(snap.packageName), emptyList())
        }

        // Every earlier step (Back too far) and up to MAX_SKIP_AHEAD later steps (fast user).
        val window = 0..minOf(steps.lastIndex, i + GuidanceConfig.MAX_SKIP_AHEAD)
        val presences = window.map { j -> presence(j, steps[j], snap, input.oem) }

        // The user tapped the highlighted control and the app moved to a new screen: the step is
        // done. This holds even when the new screen is a sheet/dialog or its postcondition cannot
        // be checked (e.g. a call or contact picker opened by the final step).
        // Authored v2 steps (exact screen/dialog posts) keep strict verification.
        val simplePost = steps[i].pre == null && (steps[i].post == null || steps[i].post is PostSpec.Legacy)
        if (simplePost && input.click == Attribution.TapTarget && tappedAndLeft(input, steps[i], snap)) {
            val verdict = when {
                i < steps.lastIndex -> Verdict.Advance(i + 1)
                input.goalPost == null -> Verdict.Completed
                else -> null
            }
            if (verdict != null) return Result(verdict, presences)
        }

        if (snap.isOverlayWindowOnTop) {
            val cur = steps[i]
            if (cur.expectedDialogs.any { SignatureScorer.score(it, snap).band == SignatureScorer.Band.MATCH }) {
                return Result(Verdict.ExpectedDialog(i), presences)
            }
            val overlayIsOnPath = presences.any { p ->
                val kind = steps[p.stepIndex].pre?.windowKind ?: ai.saarthi.net.model.WindowKind.ANY
                p.band == SignatureScorer.Band.MATCH && (kind == snap.topWindowKind || kind == ai.saarthi.net.model.WindowKind.ANY)
            }
            val dialogPost = cur.post is PostSpec.Dialog && PostSpecEvaluator.holds(cur.post, snap, input.postContext)
            if (!overlayIsOnPath && !dialogPost) return Result(Verdict.UnexpectedDialog, presences)
        }

        val goal = input.goalPost
        // Legacy goal conditions are screen-level: a dialog showing "Font size" + "Large" options
        // must not count as "font size is Large". Only a v2 DIALOG goal may be met while an overlay is up.
        val goalApplies = goal != null && (!snap.isOverlayWindowOnTop || goal is PostSpec.Dialog)
        if (goal != null && goalApplies && PostSpecEvaluator.holds(goal, snap, input.postContext)) {
            return Result(Verdict.Completed, presences)
        }

        val cur = steps[i]
        val curPost = cur.post ?: cur.expectedAfter?.let { PostSpec.Legacy(it) }
        if (curPost != null) {
            val proved = input.click == Attribution.TapTarget || curPost.isInPlace
            if (proved && PostSpecEvaluator.holds(curPost, snap, input.postContext)) {
                val verdict = when {
                    i < steps.lastIndex -> Verdict.Advance(i + 1)
                    goal == null -> Verdict.Completed
                    else -> Verdict.Hold // last step done, waiting for the goal to verify
                }
                return Result(verdict, presences)
            }
            // The click event may be missing or mis-attributed (custom views, Compose): if the
            // screen moved on, the current control is gone and the next one is visible, the
            // user did the step.
            if (input.click !is Attribution.TapOther && i < steps.lastIndex &&
                movedToNextStep(input, cur, steps[i + 1], snap)
            ) {
                return Result(Verdict.Advance(i + 1), presences)
            }
        } else if (input.click == Attribution.TapTarget && i < steps.lastIndex) {
            // High-level / legacy steps with no postcondition: advance when target tap is followed
            // by either the next step appearing on screen OR the old target vanishing on a new screen.
            val next = steps[i + 1]
            val nextPresence = presences.firstOrNull { it.stepIndex == i + 1 }
            val nextFound = nextPresence?.band == SignatureScorer.Band.MATCH ||
                StepResolver.resolveOnSnapshot(targetOf(next), snap, input.oem).isFound
            if (nextFound) {
                return Result(Verdict.Advance(i + 1), presences)
            }
            val oldStillVisible = StepResolver.resolveOnSnapshot(targetOf(cur), snap, input.oem).isFound ||
                overflowFallback(cur, snap)
            val screenChanged = (input.prevPackage != null && input.prevPackage != snap.packageName) ||
                (!input.prevActivity.isNullOrBlank() && !snap.activityClass.isNullOrBlank() && input.prevActivity != snap.activityClass) ||
                (input.prevScreenFingerprint != null && input.prevScreenFingerprint.isNotEmpty() &&
                    SignatureScorer.jaccard(input.prevScreenFingerprint, snap.interactiveFingerprint()) < 0.85f)
            if (!oldStillVisible && screenChanged) {
                return Result(Verdict.Advance(i + 1), presences)
            }
        }

        val best = presences.maxWithOrNull(
            compareBy<Presence> { it.score }
                .thenBy { if (it.stepIndex == i) 1 else 0 }
                .thenBy { if (it.stepIndex > i) 1 else 0 } // ties: never fall backward
                .thenByDescending { kotlin.math.abs(it.stepIndex - i) },
        )
        if (best != null && best.band == SignatureScorer.Band.MATCH) {
            val j = best.stepIndex
            if (input.userPinnedStep && input.click == Attribution.None && j != i) {
                return Result(Verdict.StillHere(input.click), presences)
            }
            val verdict = when {
                j > i -> Verdict.SkipAhead(j)
                j < i && wasReallyBackOn(input, j, snap) -> Verdict.Reanchor(j)
                j < i -> Verdict.StillHere(input.click) // looks like an earlier step, but we never left it here
                else -> Verdict.StillHere(input.click)
            }
            return Result(verdict, presences)
        }

        if (input.click == Attribution.TapTarget) {
            // Row 3: right control, unexpected screen (app update / A/B test).
            val next = steps.getOrNull(i + 1)
            val nextResolves = next != null && StepResolver.resolveOnSnapshot(targetOf(next), snap, input.oem).isFound
            // Final step of a plain (non-authored) plan: tapping its control IS the goal (e.g. "Call"
            // opens the contact picker). Finish instead of treating the destination as a wrong screen.
            val plainFinalStep = i == steps.lastIndex && input.goalPost == null && steps[i].pre == null
            val verdict = when {
                nextResolves -> Verdict.Advance(i + 1, divergent = true)
                plainFinalStep -> Verdict.Completed
                else -> Verdict.Replanning
            }
            return Result(verdict, presences)
        }

        val graph = input.navGraph
        val here = graph?.locate(snap)
        if (graph != null && here != null) {
            val goalNode = graph.nodeForSpec(cur.pre)
            val forward = goalNode?.let { graph.shortestPath(here.signature, it.signature) }
            val pathSigs = steps.mapNotNull { graph.nodeForSpec(it.pre)?.signature }.toSet()
            val back = graph.backDistance(here.signature, pathSigs)
            val verdict = if (forward != null && forward.isNotEmpty() && (back == null || forward.size <= back)) {
                Verdict.Reroute(forward)
            } else {
                Verdict.RecoverBack("known_subscreen")
            }
            return Result(verdict, presences)
        }

        if (best != null && best.band == SignatureScorer.Band.AMBIGUOUS) return Result(Verdict.Hold, presences)
        return Result(Verdict.UnknownScreen, presences)
    }

    /** How strongly the snapshot looks like step [j]'s pre-screen. */
    fun presence(j: Int, step: GuidanceStepNavigator.StepSpec, snap: ScreenSnapshot, oem: String? = null): Presence {
        val pre = step.pre
        val targetFound = { StepResolver.resolveOnSnapshot(targetOf(step), snap, oem).isFound || overflowFallback(step, snap) }
        if (pre == null) {
            val s = if (targetFound()) GuidanceConfig.UNINFORMATIVE_TARGET_FOUND_SCORE else GuidanceConfig.UNINFORMATIVE_TARGET_MISSING_SCORE
            return Presence(j, s, SignatureScorer.bandOf(s), mapOf("target" to s))
        }
        val r = SignatureScorer.score(pre, snap)
        if (r.score == 0f && r.breakdown["package"] == 0f) return Presence(j, 0f, SignatureScorer.Band.MISMATCH, r.breakdown)
        if (!r.informative) {
            // Package/window-only spec cannot tell screens apart: let the target decide, and keep
            // window kind as a gate (a popup step only matches while a popup is open).
            val windowOk = r.breakdown["window_kind"]?.let { it > 0f } ?: true
            val s = if (windowOk && targetFound()) GuidanceConfig.UNINFORMATIVE_TARGET_FOUND_SCORE else GuidanceConfig.UNINFORMATIVE_TARGET_MISSING_SCORE
            return Presence(j, s, SignatureScorer.bandOf(s), r.breakdown + ("target" to s))
        }
        return Presence(j, r.score, r.band, r.breakdown)
    }

    fun targetOf(step: GuidanceStepNavigator.StepSpec): TargetSpecDto =
        step.target ?: TargetSpecDto(labels = step.labels, viewIdHints = step.viewIdHints, roles = step.roles, regionHint = step.regionHint)

    private fun overflowFallback(step: GuidanceStepNavigator.StepSpec, snap: ScreenSnapshot): Boolean {
        val wantsOverflow = step.regionHint == "top_right" && step.labels.any { l ->
            val x = l.lowercase()
            "more" in x || "menu" in x || "three dots" in x
        }
        return wantsOverflow && GuidanceStepNavigator.resolveTopRightOverflowFallback(snap.toResolverSnapshot()) != null
    }
}
