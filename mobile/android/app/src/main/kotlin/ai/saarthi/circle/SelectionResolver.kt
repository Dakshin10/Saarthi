package ai.saarthi.circle

import ai.saarthi.screen.RedactedElement
import ai.saarthi.screen.RedactedSnapshot

/**
 * Resolves a drawn lasso or tap against Saarthi's [RedactedSnapshot] first,
 * keeping pixels on-device whenever the accessibility tree already explains the selection.
 */
object SelectionResolver {

    private const val MIN_COVERAGE = 0.30
    private const val MIN_SCORE = 35
    private const val AMBIGUITY_MARGIN = 12
    private const val OVERSIZE_TOLERANCE = 2.5

    enum class Action { TAP, TYPE, READ }

    data class Candidate(
        val element: RedactedElement,
        val box: SelectionBox,
        val score: Int,
        val coverage: Float,
    )

    data class SelectedTarget(
        val element: RedactedElement?,
        val confidence: Int,
        val alternatives: List<RedactedElement>,
        val selectedText: String,
        val possibleActions: Set<Action>,
        val surroundingContext: String,
        val ambiguous: Boolean,
        val reason: String,
    ) {
        val isResolved: Boolean get() = element != null
    }

    data class Placed(val element: RedactedElement, val box: SelectionBox)

    fun resolve(
        selection: ScreenSelection,
        snapshot: RedactedSnapshot,
        screenWidthPx: Int,
        screenHeightPx: Int,
    ): SelectedTarget {
        val placed = snapshot.elements.mapNotNull { el ->
            if (!el.visible || el.boundsNorm.size < 4) return@mapNotNull null
            val box = SelectionBox(
                left = (el.boundsNorm[0] * screenWidthPx).toInt(),
                top = (el.boundsNorm[1] * screenHeightPx).toInt(),
                right = (el.boundsNorm[2] * screenWidthPx).toInt(),
                bottom = (el.boundsNorm[3] * screenHeightPx).toInt(),
            )
            Placed(el, box)
        }
        return resolvePlaced(selection, placed)
    }

    fun resolvePlaced(
        selection: ScreenSelection,
        placed: List<Placed>,
    ): SelectedTarget {
        val isTap = selection.shape == SelectionShape.POINT
        val smallestUnderTap: Long = if (!isTap) 0L else placed
            .filter { !it.box.isEmpty && it.box.contains(selection.bounds.centerX, selection.bounds.centerY) }
            .minOfOrNull { it.box.area } ?: 0L

        val covered = placed.mapNotNull { (element, box) ->
            if (box.isEmpty) return@mapNotNull null
            val label = element.displayLabel()
            if (label.isBlank() && !element.clickable && element.role != "edit_text") {
                return@mapNotNull null
            }

            val overlapArea = selection.bounds.intersectionArea(box)
            if (overlapArea <= 0L) return@mapNotNull null
            val coverage = overlapArea.toDouble() / box.area.toDouble()

            if (isTap) {
                if (!box.contains(selection.bounds.centerX, selection.bounds.centerY)) return@mapNotNull null
                return@mapNotNull Candidate(
                    element,
                    box,
                    tapScore(box, element, label, smallestUnderTap),
                    coverage.toFloat(),
                )
            }

            if (coverage < MIN_COVERAGE) return@mapNotNull null
            if (!insideDrawnPath(selection, box)) return@mapNotNull null

            Candidate(element, box, score(selection, box, element, label, coverage), coverage.toFloat())
        }

        val selectedText = covered
            .sortedWith(compareBy({ it.box.top }, { it.box.left }))
            .map { it.element.displayLabel() }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(" ")

        val ranked = covered.filter { it.score >= MIN_SCORE }.sortedByDescending { it.score }
        if (ranked.isEmpty()) {
            return SelectedTarget(
                element = null,
                confidence = 0,
                alternatives = emptyList(),
                selectedText = selectedText,
                possibleActions = if (selectedText.isNotEmpty()) setOf(Action.READ) else emptySet(),
                surroundingContext = surroundingContext(selection, placed),
                ambiguous = false,
                reason = if (covered.isEmpty()) {
                    "nothing in the accessibility tree fell inside the selection"
                } else {
                    "only partial overlaps, none specific enough to name"
                },
            )
        }

        val best = ranked.first()
        val runnerUp = ranked.getOrNull(1)
        val genuineTie = runnerUp != null &&
            (best.score - runnerUp.score) <= AMBIGUITY_MARGIN &&
            !encloses(best.box, runnerUp.box) &&
            !encloses(runnerUp.box, best.box)

        return SelectedTarget(
            element = best.element,
            confidence = best.score.coerceIn(0, 100),
            alternatives = ranked.drop(1).take(3).map { it.element },
            selectedText = selectedText,
            possibleActions = actionsFor(best.element),
            surroundingContext = surroundingContext(selection, placed),
            ambiguous = genuineTie,
            reason = if (genuineTie) {
                "two elements scored within $AMBIGUITY_MARGIN of each other"
            } else {
                "covered ${(best.coverage * 100).toInt()}% of the element"
            },
        )
    }

    private fun RedactedElement.displayLabel(): String =
        (text?.trim()?.takeIf { it.isNotEmpty() } ?: contentDesc?.trim().orEmpty())

    private fun tapScore(
        box: SelectionBox,
        element: RedactedElement,
        label: String,
        smallestArea: Long,
    ): Int {
        var score = 70
        if (smallestArea > 0L) {
            val ratio = box.area.toDouble() / smallestArea.toDouble()
            if (ratio > 1.0) score -= (20 * ratio).toInt().coerceAtMost(90)
        }
        if (element.clickable || element.clickableAncestorId != null || element.role == "edit_text") score += 12
        if (label.isNotBlank()) score += 8
        return score
    }

    private fun score(
        selection: ScreenSelection,
        box: SelectionBox,
        element: RedactedElement,
        label: String,
        coverage: Double,
    ): Int {
        var score = (coverage * 70).toInt()
        if (selection.containsPoint(box.centerX, box.centerY)) score += 20
        if (element.clickable || element.clickableAncestorId != null || element.role == "edit_text") score += 12
        if (label.isNotBlank()) score += 8

        val selectionArea = selection.bounds.area.coerceAtLeast(1L)
        val ratio = box.area.toDouble() / selectionArea.toDouble()
        if (ratio > OVERSIZE_TOLERANCE) {
            val penalty = (25 * (ratio / OVERSIZE_TOLERANCE)).toInt()
            score -= penalty.coerceAtMost(90)
        }
        return score
    }

    private fun insideDrawnPath(selection: ScreenSelection, box: SelectionBox): Boolean {
        if (selection.shape == SelectionShape.RECTANGLE || selection.shape == SelectionShape.POINT) return true
        if (selection.containsPoint(box.centerX, box.centerY)) return true
        val corners = listOf(
            box.left to box.top,
            box.right to box.top,
            box.left to box.bottom,
            box.right to box.bottom,
        )
        return corners.count { (x, y) -> selection.containsPoint(x, y) } >= 2
    }

    private fun encloses(outer: SelectionBox, inner: SelectionBox): Boolean =
        outer.left <= inner.left && outer.top <= inner.top &&
            outer.right >= inner.right && outer.bottom >= inner.bottom &&
            outer.area > inner.area

    private fun actionsFor(element: RedactedElement): Set<Action> = buildSet {
        if (element.clickable || element.clickableAncestorId != null) add(Action.TAP)
        if (element.role == "edit_text") add(Action.TYPE)
        if (element.displayLabel().isNotBlank()) add(Action.READ)
    }

    private fun surroundingContext(
        selection: ScreenSelection,
        placed: List<Placed>,
        maxItems: Int = 8,
    ): String {
        val band = selection.bounds.height.coerceAtLeast(200)
        val top = selection.bounds.top - band
        val bottom = selection.bounds.bottom + band
        return placed.asSequence()
            .map { it to it.element.displayLabel() }
            .filter { (_, label) -> label.isNotBlank() }
            .filter { (p, _) -> p.box.top in top..bottom || p.box.bottom in top..bottom }
            .map { (_, label) -> label }
            .distinct()
            .take(maxItems)
            .joinToString(" · ")
    }
}
