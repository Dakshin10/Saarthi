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
import kotlin.math.hypot

/**
 * MicBubbleView (P9) — 60 dp draggable floating Saarthi orb that stays visible
 * on top of other apps when navigating outside Saarthi.
 * Uses ViewConfiguration.scaledTouchSlop to distinguish drags from taps cleanly across DPIs.
 */
@SuppressLint("ViewConstructor")
class MicBubbleView(
    context: Context,
    private val onTap: () -> Unit,
    private val onDragBy: (dx: Int, dy: Int) -> Unit = { _, _ -> },
    private val onDragEnd: () -> Unit = {},
) : FrameLayout(context) {

    enum class BubbleState { IDLE, LISTENING, THINKING, SPEAKING }

    private val density = resources.displayMetrics.density
    private val sizePx = (60 * density).toInt()
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var currentState: BubbleState = BubbleState.IDLE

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

    private var downRawX = 0f
    private var downRawY = 0f
    private var lastRawX = 0f
    private var lastRawY = 0f
    private var moved = false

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
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!moved && hypot(event.rawX - downRawX, event.rawY - downRawY) >= touchSlop) {
                        moved = true
                    }
                    if (moved) {
                        val dx = (event.rawX - lastRawX).toInt()
                        val dy = (event.rawY - lastRawY).toInt()
                        if (dx != 0 || dy != 0) {
                            onDragBy(dx, dy)
                            lastRawX = event.rawX
                            lastRawY = event.rawY
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) {
                        onDragEnd()
                    } else {
                        onTap()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (moved) onDragEnd()
                    true
                }
                else -> false
            }
        }
    }

    fun setState(state: BubbleState) {
        currentState = state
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
        if (state == BubbleState.IDLE) {
            scaleX = 1f
            scaleY = 1f
        }
        invalidate()
    }

    fun setRmsLevel(level: Float) {
        if (currentState != BubbleState.LISTENING && currentState != BubbleState.SPEAKING) return
        val clamped = level.coerceIn(0f, 1f)
        val scale = 1f + clamped * 0.14f
        scaleX = scale
        scaleY = scale
    }
}
