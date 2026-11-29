package ai.saarthi.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 27-bar voice waveform surface covering IDLE, LISTENING, THINKING, and SPEAKING.
 * Rendering-only: accepts normalized 0..1 perceptual RMS levels from VoiceController's existing PCM loop.
 */
class VoiceWaveformView(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    enum class Mode { IDLE, LISTENING, THINKING, SPEAKING }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private var mode = Mode.IDLE
    private var targetLevel = 0f
    private var shownLevel = 0f

    private val bars = FloatArray(BAR_COUNT)
    private var startMs = SystemClock.uptimeMillis()

    private val barRect = RectF()
    private var gradient: LinearGradient? = null

    fun setMode(value: Mode) {
        if (mode == value) return
        mode = value
        startMs = SystemClock.uptimeMillis()
        if (value == Mode.IDLE) {
            targetLevel = 0f
            shownLevel = 0f
            java.util.Arrays.fill(bars, 0f)
        }
        invalidate()
    }

    fun currentMode(): Mode = mode

    fun setLevel(value: Float) {
        targetLevel = value.coerceIn(0f, 1f)
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (mode != Mode.IDLE) {
                val smoothing = if (targetLevel > shownLevel) ATTACK else RELEASE
                shownLevel += (targetLevel - shownLevel) * smoothing
                advanceBars()
                invalidate()
            }
            postDelayed(this, FRAME_MS)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post(ticker)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(ticker)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        gradient = LinearGradient(
            0f, 0f, w.toFloat(), 0f,
            intArrayOf(ACCENT_EDGE, ACCENT_CORE, ACCENT_CORE, ACCENT_EDGE),
            floatArrayOf(0f, 0.28f, 0.72f, 1f),
            Shader.TileMode.CLAMP,
        )
    }

    private fun advanceBars() {
        val t = (SystemClock.uptimeMillis() - startMs) / 1000f
        for (i in bars.indices) {
            val fromCentre = abs(i - (BAR_COUNT - 1) / 2f) / ((BAR_COUNT - 1) / 2f)
            val envelope = 1f - 0.72f * fromCentre * fromCentre
            bars[i] = when (mode) {
                Mode.LISTENING -> {
                    val wave = 0.62f * sin(t * 7.5f - i * 0.55f) + 0.38f * sin(t * 4.1f + i * 0.31f)
                    val amp = 0.10f + 0.90f * shownLevel
                    (MIN_BAR + (0.5f + 0.5f * wave) * amp * envelope).coerceIn(MIN_BAR, 1f)
                }
                Mode.SPEAKING -> {
                    val wave = sin(t * 5.2f - i * 0.42f)
                    val amp = 0.28f + 0.55f * shownLevel
                    (MIN_BAR + (0.5f + 0.5f * wave) * amp * envelope).coerceIn(MIN_BAR, 1f)
                }
                Mode.THINKING -> {
                    val pulse = sin(t * 3.4f - i * 0.85f)
                    (MIN_BAR + 0.16f * (0.5f + 0.5f * pulse) * envelope).coerceIn(MIN_BAR, 1f)
                }
                Mode.IDLE -> 0f
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (mode == Mode.IDLE) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        paint.shader = gradient
        val slot = w / BAR_COUNT
        val barW = slot * 0.42f
        val radius = barW / 2f
        val cy = h / 2f
        val maxHalf = h / 2f - dp(2f)

        for (i in bars.indices) {
            val half = max(radius, bars[i] * maxHalf)
            val cx = slot * (i + 0.5f)
            barRect.set(cx - barW / 2f, cy - half, cx + barW / 2f, cy + half)
            canvas.drawRoundRect(barRect, radius, radius, paint)
        }
        paint.shader = null
    }

    private fun dp(v: Float) = v * resources.displayMetrics.density

    companion object {
        const val BAR_COUNT = 27
        private const val FRAME_MS = 16L
        private const val ATTACK = 0.55f
        private const val RELEASE = 0.12f
        private const val MIN_BAR = 0.06f
        private val ACCENT_CORE = Color.parseColor("#FFFFB300")
        private val ACCENT_EDGE = Color.parseColor("#66D97736")

        /**
         * Perceptual log-scale dBFS RMS (-60 dBFS floor -> 0f, full scale -> 1f).
         * Computed directly on the 16-bit mono PCM frame inside VoiceController.
         */
        fun computePerceptualRms(samples: ShortArray, count: Int = samples.size): Float {
            val n = minOf(count, samples.size)
            if (n <= 0) return 0f
            var sum = 0.0
            for (i in 0 until n) {
                val s = samples[i].toDouble()
                sum += s * s
            }
            val rms = sqrt(sum / n)
            if (rms < 1.0) return 0f
            val db = 20.0 * log10(rms / 32768.0)
            return ((db + 60.0) / 60.0).coerceIn(0.0, 1.0).toFloat()
        }
    }
}
