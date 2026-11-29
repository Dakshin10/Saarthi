package ai.saarthi.resolve

import ai.saarthi.net.model.TargetSpecDto
import ai.saarthi.safety.SafetyGuard
import ai.saarthi.screen.RedactedElement
import ai.saarthi.screen.RedactedSnapshot

/**
 * Pure-Kotlin step-matching and advancement engine shared between SaarthiAccessibilityService
 * and unit tests. Keeps step index, postcondition verification, multi-step skip-ahead,
 * and click verification consistent without Android AccessibilityEvent coupling.
 */
object GuidanceStepNavigator {

    data class RectBox(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    ) {
        val isEmpty: Boolean get() = right <= left || bottom <= top

        fun intersects(other: RectBox): Boolean =
            !isEmpty && !other.isEmpty &&
                left < other.right && right > other.left &&
                top < other.bottom && bottom > other.top
    }

    data class StepSpec(
        val stepId: String? = null,
        val caption: String,
        val speechText: String,
        val labels: List<String> = emptyList(),
        val viewIdHints: List<String> = emptyList(),
        val roles: List<String> = emptyList(),
        val regionHint: String? = null,
        val expectedPackage: String? = null,
        val expectedAfter: PostconditionEvaluator.Postcondition? = null,
    )

    sealed class AdvanceAction {
        data object Stay : AdvanceAction()
        data class JumpTo(val index: Int) : AdvanceAction()
        data object Complete : AdvanceAction()
    }

    data class ClickInput(
        val clickedTexts: List<String>,
        val clickedViewIds: List<String>,
        val clickBounds: RectBox?,
        val density: Float = 1f,
    )

    fun isOverflowFallbackCandidate(el: RedactedElement): Boolean {
        if (!el.visible) return false
        val tappable = el.clickable || el.clickableAncestorId != null
        if (!tappable) return false
        val cx = if (el.boundsNorm.size >= 4) (el.boundsNorm[0] + el.boundsNorm[2]) / 2f else 0f
        val cy = if (el.boundsNorm.size >= 4) (el.boundsNorm[1] + el.boundsNorm[3]) / 2f else 1f
        val inTopRight = el.region == "top_right" || (cx >= 0.65f && cy <= 0.22f)
        if (!inTopRight) return false
        val vid = el.viewId.orEmpty().lowercase()
        val desc = el.contentDesc.orEmpty().lowercase()
        val txt = el.text.orEmpty().lowercase()
        val hasMenuToken = Regex("(?<![a-z])menu(?![a-z])").containsMatchIn(vid)
        return "overflow" in vid ||
            hasMenuToken ||
            "more_options" in vid ||
            "more_menu" in vid ||
            "more" in desc ||
            "menu" in desc ||
            "option" in desc ||
            txt == "⋮" ||
            "more" in txt
    }

    /**
     * Resolves a top-right overflow icon index on live screens:
     * 1) Prefer explicit overflow/menu indicators (`isOverflowFallbackCandidate`).
     * 2) Otherwise select the rightmost compact tappable icon in the top app bar
     *    (`cy <= 0.16`, `right >= 0.85`, width < 0.25) so unlabeled Compose/M3 `⋮` icons still highlight.
     */
    fun resolveTopRightOverflowFallback(snap: RedactedSnapshot): Int? {
        val explicit = snap.elements.indexOfFirst { isOverflowFallbackCandidate(it) }
        if (explicit >= 0) return explicit

        return snap.elements.withIndex()
            .filter { (_, el) ->
                if (!el.visible) return@filter false
                val tappable = el.clickable || el.clickableAncestorId != null
                if (!tappable || el.boundsNorm.size < 4) return@filter false
                val left = el.boundsNorm[0]
                val top = el.boundsNorm[1]
                val right = el.boundsNorm[2]
                val bottom = el.boundsNorm[3]
                val width = (right - left).coerceAtLeast(0f)
                val cy = (top + bottom) / 2f
                right >= 0.85f && cy <= 0.16f && width > 0f && width < 0.25f &&
                    el.role in setOf("image_button", "button", "image", "other")
            }
            .maxByOrNull { (_, el) -> el.boundsNorm[2] + (el.boundsNorm[0] + el.boundsNorm[2]) / 2f }
            ?.index
    }

    fun matchesClick(
        step: StepSpec,
        click: ClickInput,
        activeTargetBounds: RectBox?,
        recentTargetBounds: RectBox?,
    ): Boolean {
        val wantedTokens = step.labels.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        val normalizedTexts = click.clickedTexts.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        val normalizedIds = click.clickedViewIds.map { it.trim().lowercase() }.filter { it.isNotEmpty() }

        val viewIdMatches = step.viewIdHints.any { hint ->
            val h = hint.trim().lowercase()
            h.isNotEmpty() && normalizedIds.any { cid -> cid.contains(h) }
        }

        val textMatches = wantedTokens.isNotEmpty() && normalizedTexts.any { ct ->
            wantedTokens.any { w ->
                ct == w ||
                    containsWholeWord(ct, w) ||
                    (ct.length >= 2 && w.length >= 2 && (ct.contains(w) || w.contains(ct)))
            }
        }

        val tolerance = 24f * click.density.coerceAtLeast(1f)
        val clickRect = click.clickBounds
        val candidateBounds = activeTargetBounds ?: recentTargetBounds
        val boundsMatch = if (clickRect != null && !clickRect.isEmpty && candidateBounds != null && !candidateBounds.isEmpty) {
            val expanded = RectBox(
                candidateBounds.left - tolerance,
                candidateBounds.top - tolerance,
                candidateBounds.right + tolerance,
                candidateBounds.bottom + tolerance,
            )
            clickRect.intersects(expanded) || isToggleInSameRow(step, clickRect, candidateBounds, tolerance)
        } else {
            false
        }

        return textMatches || viewIdMatches || boundsMatch
    }

    private fun isToggleInSameRow(
        step: StepSpec,
        clickRect: RectBox,
        targetBounds: RectBox,
        tolerance: Float,
    ): Boolean {
        val isToggleStep = step.roles.any { it in setOf("switch", "radio", "checkbox") }
        if (!isToggleStep) return false
        return clickRect.top <= targetBounds.bottom + tolerance &&
            clickRect.bottom >= targetBounds.top - tolerance
    }

    private fun containsWholeWord(haystack: String, needle: String): Boolean {
        if (needle.isEmpty()) return false
        return Regex("(?<!\\p{L})${Regex.escape(needle)}(?!\\p{L})").containsMatchIn(haystack)
    }

    /**
     * Evaluate whether package transition or step postcondition proves the current step
     * has already been completed.
     */
    fun evaluateStepCompletion(
        steps: List<StepSpec>,
        currentIndex: Int,
        foregroundPackage: String,
        previousPackage: String?,
        snapshot: RedactedSnapshot?,
        currentTargetVisible: Boolean,
    ): AdvanceAction {
        if (steps.isEmpty() || currentIndex !in steps.indices) return AdvanceAction.Stay

        // Walk forward through open-app steps whose expectedPackage is already in foreground.
        var idx = currentIndex
        while (idx in steps.indices) {
            val expPkg = steps[idx].expectedPackage
            if (expPkg != null && PostconditionEvaluator.matchesPackage(foregroundPackage, expPkg)) {
                if (idx == steps.lastIndex) {
                    return AdvanceAction.Complete
                }
                idx++
            } else {
                break
            }
        }
        if (idx != currentIndex) {
            return AdvanceAction.JumpTo(idx)
        }

        val cur = steps[currentIndex]
        val post = cur.expectedAfter
        if (snapshot != null && post != null) {
            val postSatisfied = when (post) {
                is PostconditionEvaluator.Postcondition.PackageOnly -> {
                    val pkgChanged = previousPackage != null &&
                        !PostconditionEvaluator.matchesPackage(previousPackage, foregroundPackage)
                    (cur.expectedPackage != null || pkgChanged) &&
                        PostconditionEvaluator.evaluate(post, snapshot)
                }
                is PostconditionEvaluator.Postcondition.RowSubtitle -> {
                    PostconditionEvaluator.evaluate(post, snapshot)
                }
                is PostconditionEvaluator.Postcondition.ElementState -> {
                    if (post.checked != null) {
                        PostconditionEvaluator.evaluate(post, snapshot)
                    } else {
                        !currentTargetVisible && PostconditionEvaluator.evaluate(post, snapshot)
                    }
                }
                is PostconditionEvaluator.Postcondition.AnyOfLabels -> {
                    !currentTargetVisible && PostconditionEvaluator.evaluate(post, snapshot)
                }
            }
            if (postSatisfied) {
                return if (currentIndex == steps.lastIndex) {
                    AdvanceAction.Complete
                } else {
                    AdvanceAction.JumpTo(currentIndex + 1)
                }
            }
        }
        return AdvanceAction.Stay
    }

    /**
     * When the current step target is absent on screen and skip-ahead is permitted,
     * check up to 3 upcoming steps across visible + offscreen snapshots, respecting SafetyGuard.
     */
    fun findSkipAheadIndex(
        steps: List<StepSpec>,
        currentIndex: Int,
        visibleSnap: RedactedSnapshot?,
        offscreenSnap: RedactedSnapshot? = null,
    ): Int? {
        if (steps.isEmpty() || currentIndex !in steps.indices) return null
        val stepSummaries = steps.mapIndexed { sIdx, s ->
            SafetyGuard.StepSummary(
                stepId = s.stepId ?: "step_$sIdx",
                resourceId = s.viewIdHints.firstOrNull().orEmpty(),
                irreversible = s.labels.any { lbl ->
                    lbl.lowercase() in setOf("pay", "send", "submit", "confirm", "delete")
                },
            )
        }
        val maxLookahead = minOf(steps.lastIndex, currentIndex + 3)
        for (candidateIdx in (currentIndex + 1)..maxLookahead) {
            val candidate = steps[candidateIdx]
            val candidateId = candidate.stepId ?: "step_$candidateIdx"
            val blocked = visibleSnap != null && SafetyGuard.blocksIrreversibleJump(stepSummaries, candidateId) { hint ->
                visibleSnap.elements.firstOrNull { el ->
                    el.viewId?.contains(hint, ignoreCase = true) == true
                }?.text
            }
            if (blocked) break

            val spec = TargetSpecDto(
                labels = candidate.labels,
                viewIdHints = candidate.viewIdHints,
                roles = candidate.roles,
                regionHint = candidate.regionHint,
            )
            val visHit = visibleSnap != null && (
                StepResolver.resolve(spec, visibleSnap).elementId != null ||
                    (candidate.regionHint == "top_right" && visibleSnap.elements.any(::isOverflowFallbackCandidate))
                )
            val offHit = !visHit && offscreenSnap != null && StepResolver.resolve(spec, offscreenSnap).elementId != null
            if (visHit || offHit) {
                return candidateIdx
            }
        }
        return null
    }
}
