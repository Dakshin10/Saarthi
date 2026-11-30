package ai.saarthi.overlay

import ai.saarthi.resolve.GuidanceConfig
import ai.saarthi.resolve.StepResolver

/**
 * Highlight precision rules (Guidance Engine v2, Phase 9), kept pure so they are unit-tested.
 */
object HighlightGate {

    enum class RingStyle { SOLID, SOFT }

    /** Stale-highlight invariant: draw only for the latest settled snapshot. */
    fun canDraw(highlightSnapshotId: Long?, latestSettledSnapshotId: Long?): Boolean =
        highlightSnapshotId != null && highlightSnapshotId == latestSettledSnapshotId

    fun styleFor(confidence: StepResolver.Confidence): RingStyle =
        if (confidence == StepResolver.Confidence.LOW) RingStyle.SOFT else RingStyle.SOLID

    data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
    }

    /**
     * Ring box in overlay coordinates: map screen px by subtracting the overlay origin, pad to at
     * least 48 dp, then clip to the visible band. Returns null if nothing meaningful is visible.
     */
    fun ringBox(
        targetScreenPx: Box,
        overlayOriginX: Float,
        overlayOriginY: Float,
        density: Float,
        visible: Box,
    ): Box? {
        val minPx = GuidanceConfig.MIN_RING_SIZE_DP * density
        var l = targetScreenPx.left - overlayOriginX
        var t = targetScreenPx.top - overlayOriginY
        var r = targetScreenPx.right - overlayOriginX
        var b = targetScreenPx.bottom - overlayOriginY
        if (r - l < minPx) {
            val pad = (minPx - (r - l)) / 2f
            l -= pad
            r += pad
        }
        if (b - t < minPx) {
            val pad = (minPx - (b - t)) / 2f
            t -= pad
            b += pad
        }
        val cl = maxOf(l, visible.left)
        val ct = maxOf(t, visible.top)
        val cr = minOf(r, visible.right)
        val cb = minOf(b, visible.bottom)
        if (cr - cl <= 0f || cb - ct <= 0f) return null
        return Box(cl, ct, cr, cb)
    }

    /** Spoken position cue for low-confidence highlights, e.g. "at the top right of the screen". */
    fun positionCue(boundsNorm: List<Float>, lang: String): String {
        val region = ai.saarthi.screen.ScreenSnapshot.regionOf(boundsNorm)
        val (row, col) = region.split('_').let { it[0] to it.getOrElse(1) { "center" } }
        return when (lang) {
            "ta" -> "திரையின் ${ROW_TA.getValue(row)} ${COL_TA.getValue(col)} பகுதியில்"
            "hi" -> "स्क्रीन के ${ROW_HI.getValue(row)} ${COL_HI.getValue(col)} में"
            else -> "at the ${ROW_EN.getValue(row)} ${COL_EN.getValue(col)} of the screen".replace("middle center", "middle")
        }
    }

    private val ROW_EN = mapOf("top" to "top", "middle" to "middle", "bottom" to "bottom")
    private val COL_EN = mapOf("left" to "left", "center" to "center", "right" to "right")
    private val ROW_TA = mapOf("top" to "மேல்", "middle" to "நடு", "bottom" to "கீழ்")
    private val COL_TA = mapOf("left" to "இடது", "center" to "மைய", "right" to "வலது")
    private val ROW_HI = mapOf("top" to "ऊपर", "middle" to "बीच", "bottom" to "नीचे")
    private val COL_HI = mapOf("left" to "बाएँ", "center" to "बीच", "right" to "दाएँ")
}
