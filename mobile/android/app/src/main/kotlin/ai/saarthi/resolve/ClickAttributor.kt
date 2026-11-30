package ai.saarthi.resolve

import ai.saarthi.screen.SignatureScorer

/**
 * Classifies what the user actually tapped (Guidance Engine v2, Phase 4).
 *
 * A click is evidence for the verifier, never a reason to advance on its own: the step advances
 * only when the settled screen proves the step's postcondition. Some apps (custom views, some
 * Compose/Flutter apps, WebViews) emit no clean click events; a missing click is never an error.
 */
object ClickAttributor {

    /** Plain copy of the clicked node (from AccessibilityEvent.source), normalized bounds. */
    data class ClickSource(
        val resourceId: String?,
        val texts: List<String>,
        val boundsNorm: List<Float>?,
        val clickable: Boolean,
    ) {
        fun summary(): String = texts.firstOrNull()?.take(SUMMARY_MAX_CHARS) ?: resourceId?.substringAfterLast('/') ?: "control"
    }

    /** The control Saarthi is currently highlighting. */
    data class TargetRef(
        val resourceId: String?,
        val texts: List<String>,
        val boundsNorm: List<Float>?,
        val labels: List<String> = emptyList(),
        /** "Pick one" step (a person/chat row): any full-width list row is the right tap. */
        val anyListRow: Boolean = false,
    )

    sealed class Attribution {
        data object None : Attribution()
        data object TapTarget : Attribution()
        data class TapOther(val nodeSummary: String) : Attribution()
    }

    data class ClickRecord(val attribution: Attribution, val atMs: Long, val snapshotId: Long) {
        fun isFresh(nowMs: Long): Boolean = nowMs - atMs <= GuidanceConfig.CLICK_ATTRIBUTION_TTL_MS
    }

    private const val SUMMARY_MAX_CHARS = 40

    fun attribute(source: ClickSource, target: TargetRef?): Attribution {
        if (target == null) {
            return if (source.clickable || source.texts.isNotEmpty()) Attribution.TapOther(source.summary()) else Attribution.None
        }
        // The user tapped a control carrying the step's label: right tap, wherever we highlighted.
        if (target.labels.isNotEmpty() && source.texts.isNotEmpty() &&
            SignatureScorer.labelMatches(target.labels, source.texts)
        ) {
            return Attribution.TapTarget
        }
        if (target.anyListRow && isListRow(source.boundsNorm)) return Attribution.TapTarget
        val sameId = source.resourceId != null && source.resourceId == target.resourceId
        val sameText = target.texts.isEmpty() || SignatureScorer.labelMatches(target.texts, source.texts)
        if (sameId && sameText) return Attribution.TapTarget

        val s = source.boundsNorm
        val t = target.boundsNorm
        if (s != null && t != null && s.size >= 4 && t.size >= 4) {
            if (iou(s, t) >= GuidanceConfig.CLICK_BOUNDS_IOU_THRESHOLD) return Attribution.TapTarget
            // Ancestor (row containing the label) or descendant (icon inside the button).
            val reasonableAncestor = area(s) <= GuidanceConfig.MAX_CLICKABLE_ANCESTOR_AREA_RATIO
            if ((reasonableAncestor && contains(s, t)) || contains(t, s)) return Attribution.TapTarget
        }
        return Attribution.TapOther(source.summary())
    }

    private const val LIST_ROW_MIN_WIDTH = 0.8f
    private const val LIST_ROW_TOP = 0.1f
    private const val LIST_ROW_BOTTOM = 0.92f
    private const val LIST_ROW_MAX_HEIGHT = 0.18f

    private fun isListRow(b: List<Float>?): Boolean =
        b != null && b.size >= 4 && (b[2] - b[0]) >= LIST_ROW_MIN_WIDTH &&
            b[1] >= LIST_ROW_TOP && b[3] <= LIST_ROW_BOTTOM && (b[3] - b[1]) <= LIST_ROW_MAX_HEIGHT

    fun iou(a: List<Float>, b: List<Float>): Float {
        val ix = (minOf(a[2], b[2]) - maxOf(a[0], b[0])).coerceAtLeast(0f)
        val iy = (minOf(a[3], b[3]) - maxOf(a[1], b[1])).coerceAtLeast(0f)
        val inter = ix * iy
        val union = area(a) + area(b) - inter
        return if (union <= 0f) 0f else inter / union
    }

    private fun area(r: List<Float>) = ((r[2] - r[0]).coerceAtLeast(0f)) * ((r[3] - r[1]).coerceAtLeast(0f))

    private fun contains(outer: List<Float>, inner: List<Float>): Boolean =
        area(inner) > 0f && outer[0] <= inner[0] && outer[1] <= inner[1] && outer[2] >= inner[2] && outer[3] >= inner[3]
}

/** Typing-step evidence: only "is the field non-empty", never the text itself. */
class TextEntryTracker {
    var lastNonEmpty: Boolean = false
        private set
    var atMs: Long = 0L
        private set

    /** Password/sensitive fields are ignored entirely. */
    fun onTextChanged(nonEmpty: Boolean, isSensitiveField: Boolean, nowMs: Long) {
        if (isSensitiveField) return
        lastNonEmpty = nonEmpty
        atMs = nowMs
    }

    fun reset() {
        lastNonEmpty = false
        atMs = 0L
    }
}

/** Scroll-step evidence: last direction the user scrolled. */
class ScrollTracker {
    enum class Direction { UP, DOWN, NONE }

    var lastDirection: Direction = Direction.NONE
        private set

    /** [deltaY] > 0 means content moved so the user scrolled down (toward later items). */
    fun onScrolled(deltaY: Int, fromIndexDelta: Int = 0) {
        val signal = if (deltaY != 0) deltaY else fromIndexDelta
        lastDirection = when {
            signal > 0 -> Direction.DOWN
            signal < 0 -> Direction.UP
            else -> lastDirection
        }
    }

    fun reset() {
        lastDirection = Direction.NONE
    }
}
