package ai.saarthi.circle

/** A point in screen pixels. */
data class SelectionPoint(val x: Int, val y: Int)

/** Axis-aligned box in screen pixels. */
data class SelectionBox(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val area: Long get() = width.toLong() * height.toLong()
    val centerX: Int get() = left + width / 2
    val centerY: Int get() = top + height / 2
    val isEmpty: Boolean get() = width <= 0 || height <= 0

    fun contains(x: Int, y: Int): Boolean =
        x in left..right && y in top..bottom

    fun intersectionArea(other: SelectionBox): Long {
        val l = maxOf(left, other.left)
        val t = maxOf(top, other.top)
        val r = minOf(right, other.right)
        val b = minOf(bottom, other.bottom)
        if (r <= l || b <= t) return 0L
        return (r - l).toLong() * (b - t).toLong()
    }

    companion object {
        val EMPTY = SelectionBox(0, 0, 0, 0)

        fun around(points: List<SelectionPoint>): SelectionBox {
            if (points.isEmpty()) return EMPTY
            var l = points[0].x
            var t = points[0].y
            var r = points[0].x
            var b = points[0].y
            for (p in points) {
                if (p.x < l) l = p.x
                if (p.x > r) r = p.x
                if (p.y < t) t = p.y
                if (p.y > b) b = p.y
            }
            return SelectionBox(l, t, r, b)
        }
    }
}

enum class SelectionShape {
    RECTANGLE,
    CIRCLE,
    FREEFORM,
    POINT,
}

/**
 * Completed on-screen selection with polygon ray-cast containment.
 */
data class ScreenSelection(
    val shape: SelectionShape,
    val path: List<SelectionPoint>,
    val bounds: SelectionBox,
    val packageName: String,
    val screenSignature: String,
    val capturedAtMs: Long,
    val cropPath: String? = null,
) {
    val hasPixels: Boolean get() = cropPath != null

    fun containsPoint(x: Int, y: Int): Boolean = when (shape) {
        SelectionShape.RECTANGLE, SelectionShape.POINT -> bounds.contains(x, y)
        SelectionShape.CIRCLE, SelectionShape.FREEFORM ->
            if (path.size < 3) bounds.contains(x, y) else polygonContains(x, y)
    }

    private fun polygonContains(x: Int, y: Int): Boolean {
        var inside = false
        var j = path.size - 1
        for (i in path.indices) {
            val xi = path[i].x.toDouble()
            val yi = path[i].y.toDouble()
            val xj = path[j].x.toDouble()
            val yj = path[j].y.toDouble()
            val straddles = (yi > y) != (yj > y)
            if (straddles) {
                val crossingX = (xj - xi) * (y - yi) / (yj - yi) + xi
                if (x < crossingX) inside = !inside
            }
            j = i
        }
        return inside
    }

    companion object {
        fun fromPath(
            shape: SelectionShape,
            path: List<SelectionPoint>,
            packageName: String,
            screenSignature: String,
            capturedAtMs: Long,
            cropPath: String? = null,
        ) = ScreenSelection(
            shape = shape,
            path = path,
            bounds = SelectionBox.around(path),
            packageName = packageName,
            screenSignature = screenSignature,
            capturedAtMs = capturedAtMs,
            cropPath = cropPath,
        )
    }
}

enum class CircleIntent {
    EXPLAIN,
    HOW_TO_USE,
    TRANSLATE,
    GUIDED_STEP,
}

data class CircleTurn(
    val request: String,
    val intent: CircleIntent,
    val response: String,
    val timestampMs: Long,
)
