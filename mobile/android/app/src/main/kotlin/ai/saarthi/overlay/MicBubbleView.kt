package ai.saarthi.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.TextView
import kotlin.math.abs

/**
 * MicBubbleView (P9) — 60 dp draggable floating Saarthi orb that stays visible
 * on top of other apps when navigating outside Saarthi.
 * Distinguishes drag gestures from taps so users can move it anywhere on screen.
 */
@SuppressLint("ViewConstructor")
class MicBubbleView(
    context: Context,
    private val onTap: () -> Unit,
    private val onDragBy: (dx: Int, dy: Int) -> Unit = { _, _ -> },
    private val onLongPress: (() -> Unit)? = null,
) : FrameLayout(context) {

    enum class BubbleState { IDLE, LISTENING, THINKING, SPEAKING }

    private val density = resources.displayMetrics.density
    private val sizePx = (60 * density).toInt()

    private val ringDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.parseColor("#8C4A1A"))
        setStroke((3 * density).toInt(), Color.parseColor("#FFB300"))
    }

    private val iconText = TextView(context).apply {
        text = "✦"
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
        gravity = Gravity.CENTER
    }

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downRawX = 0f
    private var downRawY = 0f
    private var lastRawX = 0f
    private var lastRawY = 0f
    private var moved = false
    private var longPressed = false
    private val longPressRunnable = Runnable {
        if (!moved && onLongPress != null) {
            longPressed = true
            onLongPress.invoke()
        }
    }

    init {
        layoutParams = LayoutParams(sizePx, sizePx)
        elevation = 12f * density
        background = ringDrawable
        addView(iconText, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    lastRawX = event.rawX
                    lastRawY = event.rawY
                    moved = false
                    longPressed = false
                    if (onLongPress != null) {
                        postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout().toLong())
                    }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!moved) {
                        val totalDx = abs(event.rawX - downRawX)
                        val totalDy = abs(event.rawY - downRawY)
                        if (totalDx > touchSlop || totalDy > touchSlop) {
                            moved = true
                            removeCallbacks(longPressRunnable)
                        }
                    }
                    if (moved) {
                        val dx = (event.rawX - lastRawX).toInt()
                        val dy = (event.rawY - lastRawY).toInt()
                        onDragBy(dx, dy)
                        lastRawX = event.rawX
                        lastRawY = event.rawY
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    removeCallbacks(longPressRunnable)
                    if (!moved && !longPressed) {
                        onTap()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(longPressRunnable)
                    false
                }
                else -> false
            }
        }
    }

    fun setState(state: BubbleState) {
        val strokeColor = when (state) {
            BubbleState.IDLE -> Color.parseColor("#FFB300")
            BubbleState.LISTENING -> Color.parseColor("#FF7043")
            BubbleState.THINKING -> Color.parseColor("#29B6F6")
            BubbleState.SPEAKING -> Color.parseColor("#66BB6A")
        }
        iconText.text = when (state) {
            BubbleState.LISTENING -> "🎤"
            else -> "✦"
        }
        ringDrawable.setStroke((3 * density).toInt(), strokeColor)
        invalidate()
    }
}
