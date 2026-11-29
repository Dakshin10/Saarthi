package ai.saarthi.screen

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import java.io.ByteArrayOutputStream

/**
 * Phase 11: Layer 3 Vision Fallback — sparseness check, secure-window error handling,
 * on-device content-region blur, numbered marks, and downscale/compress before upload.
 */
object VisionFallbackHelper {

    data class NumberedMark(
        val number: Int,
        val elementId: String,
        val boundsNorm: List<Float>,
    )

    fun isTreeSparse(elements: List<RedactedElement>, minLabeledClickables: Int = 3): Boolean {
        val labeledClickables = elements.count { el ->
            el.clickable && (!el.text.isNullOrBlank() || !el.contentDesc.isNullOrBlank())
        }
        return labeledClickables < minLabeledClickables
    }

    fun isSecureScreenshotError(errorCode: Int): Boolean {
        return errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW
    }

    fun assignNumberedMarks(elements: List<RedactedElement>): List<NumberedMark> {
        var nextNum = 1
        val marks = ArrayList<NumberedMark>()
        for (el in elements) {
            if (el.visible && (el.clickable || el.clickableAncestorId != null)) {
                marks.add(NumberedMark(nextNum++, el.id, el.boundsNorm))
            }
        }
        return marks
    }

    fun computeDownscaledDimensions(width: Int, height: Int, maxDimPx: Int = 1024): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return Pair(1, 1)
        val longest = maxOf(width, height)
        if (longest <= maxDimPx) return Pair(width, height)
        val scale = maxDimPx.toFloat() / longest.toFloat()
        return Pair(
            maxOf(1, (width * scale).toInt()),
            maxOf(1, (height * scale).toInt()),
        )
    }

    /**
     * Pure pixel-block blur for sensitive/content regions before any upload.
     * Works on any ARGB int array so both on-device bitmaps and unit tests can verify blur.
     */
    fun pixelateRegion(
        pixels: IntArray,
        width: Int,
        height: Int,
        regionLeft: Int,
        regionTop: Int,
        regionRight: Int,
        regionBottom: Int,
        blockSize: Int = 16,
    ) {
        val x0 = regionLeft.coerceIn(0, width)
        val y0 = regionTop.coerceIn(0, height)
        val x1 = regionRight.coerceIn(x0, width)
        val y1 = regionBottom.coerceIn(y0, height)
        val step = blockSize.coerceAtLeast(2)

        var by = y0
        while (by < y1) {
            var bx = x0
            while (bx < x1) {
                val sampleColor = pixels[by * width + bx]
                val endY = minOf(by + step, y1)
                val endX = minOf(bx + step, x1)
                for (yy in by until endY) {
                    val rowOffset = yy * width
                    for (xx in bx until endX) {
                        pixels[rowOffset + xx] = sampleColor
                    }
                }
                bx += step
            }
            by += step
        }
    }

    fun blurAndAnnotateForUpload(
        source: Bitmap,
        elements: List<RedactedElement>,
        marks: List<NumberedMark>,
        maxDimPx: Int = 1024,
        jpegQuality: Int = 75,
    ): ByteArray {
        val (targetW, targetH) = computeDownscaledDimensions(source.width, source.height, maxDimPx)
        val scaled = Bitmap.createScaledBitmap(source, targetW, targetH, true)
        val mutable = scaled.copy(Bitmap.Config.ARGB_8888, true)
        if (scaled !== source) scaled.recycle()

        // 1. Blur non-button text/input content regions before drawing numbered marks
        val pixels = IntArray(targetW * targetH)
        mutable.getPixels(pixels, 0, targetW, 0, 0, targetW, targetH)
        for (el in elements) {
            if (!el.clickable && (el.role == "text" || el.role == "input")) {
                val l = (el.boundsNorm[0] * targetW).toInt()
                val t = (el.boundsNorm[1] * targetH).toInt()
                val r = (el.boundsNorm[2] * targetW).toInt()
                val b = (el.boundsNorm[3] * targetH).toInt()
                pixelateRegion(pixels, targetW, targetH, l, t, r, b, blockSize = 16)
            }
        }
        mutable.setPixels(pixels, 0, targetW, 0, 0, targetW, targetH)

        // 2. Draw numbered boxes over clickable targets
        val canvas = Canvas(mutable)
        val boxPaint = Paint().apply {
            color = Color.parseColor("#D49B28")
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        val bgPaint = Paint().apply {
            color = Color.parseColor("#D49B28")
            style = Paint.Style.FILL
        }
        val textPaint = Paint().apply {
            color = Color.BLACK
            textSize = 24f
            isFakeBoldText = true
        }
        for (m in marks) {
            val l = (m.boundsNorm[0] * targetW).toInt()
            val t = (m.boundsNorm[1] * targetH).toInt()
            val r = (m.boundsNorm[2] * targetW).toInt()
            val b = (m.boundsNorm[3] * targetH).toInt()
            canvas.drawRect(Rect(l, t, r, b), boxPaint)
            canvas.drawRect(Rect(l, t, l + 36, t + 32), bgPaint)
            canvas.drawText("${m.number}", (l + 6).toFloat(), (t + 24).toFloat(), textPaint)
        }

        val out = ByteArrayOutputStream()
        mutable.compress(Bitmap.CompressFormat.JPEG, jpegQuality, out)
        mutable.recycle()
        return out.toByteArray()
    }
}
