package ai.saarthi.circle

import ai.saarthi.overlay.SaarthiOverlayTheme
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import kotlin.math.hypot

/**
 * Full-screen touchable overlay for Circle-to-Ask: dims the screen and punches out
 * the user's drawn lasso or tap with PorterDuff.CLEAR so the target stays crisp.
 */
class CircleSelectionView(
    context: Context,
    private val onSelectionComplete: (List<SelectionPoint>, SelectionShape) -> Unit,
    private val onCancel: () -> Unit,
) : View(context) {

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private val points = mutableListOf<SelectionPoint>()
    private val livePath = Path()

    private var drawing = false
    private var committed = false
    private var settle = 0f
    private var settleAnimator: ValueAnimator? = null
    private var scrimAlpha = 0f
    private var entryAnimator: ValueAnimator? = null

    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = SaarthiOverlayTheme.CIRCLE_SCRIM
    }
    private val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = SaarthiOverlayTheme.HIGHLIGHT_GOLD
        strokeWidth = 4f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = SaarthiOverlayTheme.GLOW_AMBER_MID
        strokeWidth = 12f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = SaarthiOverlayTheme.CIRCLE_HINT_INK
        textSize = 16f * density
        textAlign = Paint.Align.CENTER
    }
    private var hintText: String = ""

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null)
        isFocusableInTouchMode = true
        entryAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 180L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                scrimAlpha = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun setHint(text: String) {
        hintText = text
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (committed) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                points.clear()
                livePath.reset()
                drawing = true
                settleAnimator?.cancel()
                settle = 0f
                addPoint(event.x, event.y, force = true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!drawing) return true
                for (i in 0 until event.historySize) {
                    addPoint(event.getHistoricalX(i), event.getHistoricalY(i))
                }
                addPoint(event.x, event.y)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!drawing) return true
                drawing = false
                addPoint(event.x, event.y, force = true)
                complete()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                drawing = false
                points.clear()
                livePath.reset()
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
            onCancel()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun addPoint(x: Float, y: Float, force: Boolean = false) {
        val px = x.toInt()
        val py = y.toInt()
        val last = points.lastOrNull()
        if (!force && last != null) {
            if (hypot((px - last.x).toFloat(), (py - last.y).toFloat()) < MIN_POINT_SPACING_DP * density) {
                return
            }
        }
        points.add(SelectionPoint(px, py))
        if (points.size == 1) livePath.moveTo(x, y) else livePath.lineTo(x, y)
    }

    private fun complete() {
        val shape = classify()
        if (shape == null) {
            onCancel()
            return
        }
        committed = true
        settleAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 220L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                settle = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        onSelectionComplete(points.toList(), shape)
    }

    private fun classify(): SelectionShape? {
        if (points.isEmpty()) return null
        val box = SelectionBox.around(points)
        val movedFar = box.width > touchSlop || box.height > touchSlop
        if (!movedFar) {
            return if (points.size <= MAX_TAP_POINTS) SelectionShape.POINT else null
        }
        val minPx = (MIN_SELECTION_DP * density).toInt()
        if (box.width < minPx && box.height < minPx) return null
        return SelectionShape.FREEFORM
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        scrimPaint.alpha = (SCRIM_ALPHA * scrimAlpha).toInt()
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)

        if (points.isEmpty()) {
            if (hintText.isNotEmpty()) {
                hintPaint.alpha = (220 * scrimAlpha).toInt()
                canvas.drawText(hintText, width / 2f, height * 0.42f, hintPaint)
            }
            return
        }

        if (points.size == 1) {
            val p = points.first()
            val r = TAP_REVEAL_DP * density
            canvas.drawCircle(p.x.toFloat(), p.y.toFloat(), r, clearPaint)
            canvas.drawCircle(p.x.toFloat(), p.y.toFloat(), r, glowPaint)
            canvas.drawCircle(p.x.toFloat(), p.y.toFloat(), r, strokePaint)
            return
        }

        val fillPath = Path(livePath).apply { close() }
        canvas.drawPath(fillPath, clearPaint)

        if (committed && settle > 0f) {
            val box = SelectionBox.around(points)
            val inset = (1f - settle) * 6f * density
            val rect = RectF(box.left + inset, box.top + inset, box.right - inset, box.bottom - inset)
            glowPaint.alpha = (85 * settle).toInt()
            canvas.drawRoundRect(rect, 14f * density, 14f * density, glowPaint)
        }
        glowPaint.alpha = 85
        canvas.drawPath(livePath, glowPaint)
        canvas.drawPath(livePath, strokePaint)
    }

    override fun onDetachedFromWindow() {
        entryAnimator?.cancel()
        settleAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    private companion object {
        const val SCRIM_ALPHA = 179f
        const val MIN_POINT_SPACING_DP = 3f
        const val MIN_SELECTION_DP = 24f
        const val TAP_REVEAL_DP = 34f
        const val MAX_TAP_POINTS = 6
    }
}
