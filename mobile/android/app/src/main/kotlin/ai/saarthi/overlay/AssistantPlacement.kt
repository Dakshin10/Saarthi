package ai.saarthi.overlay

/**
 * Pure-Kotlin placement math for draggable floating assistant surfaces.
 * Keeps clamping, edge/center snapping, and keyboard avoidance independent of Android View state.
 */
object AssistantPlacement {

    fun snapMarginPx(density: Float): Int = (12f * density).toInt()

    fun clamp(x: Int, y: Int, w: Int, h: Int, safe: CardPlacement.RectF): Pair<Int, Int> {
        val safeL = safe.left.toInt()
        val safeT = safe.top.toInt()
        val safeR = safe.right.toInt()
        val safeB = safe.bottom.toInt()
        val maxX = (safeR - w).coerceAtLeast(safeL)
        val maxY = (safeB - h).coerceAtLeast(safeT)
        return x.coerceIn(safeL, maxX) to y.coerceIn(safeT, maxY)
    }

    /**
     * Snaps a released floating bubble horizontally to the nearest edge (left/right third)
     * or center when dropped in the middle third.
     */
    fun snapX(x: Int, w: Int, safe: CardPlacement.RectF, density: Float): Int {
        val margin = snapMarginPx(density)
        val safeL = safe.left.toInt()
        val safeR = safe.right.toInt()
        val safeW = (safeR - safeL).coerceAtLeast(w)
        val centre = x + w / 2
        val third = safeW / 3
        val target = when {
            centre < safeL + third -> safeL + margin
            centre > safeR - third -> safeR - w - margin
            else -> safeL + (safeW - w) / 2
        }
        val maxX = (safeR - w).coerceAtLeast(safeL)
        return target.coerceIn(safeL, maxX)
    }

    /**
     * Lifts the floating surface clear of an open IME keyboard only when it actually overlaps.
     */
    fun avoidKeyboard(y: Int, h: Int, imeTopPx: Int, gapPx: Int): Int? {
        if (imeTopPx <= 0) return null
        val bottom = y + h
        if (bottom <= imeTopPx - gapPx) return null
        return (imeTopPx - gapPx - h).coerceAtLeast(0)
    }
}
