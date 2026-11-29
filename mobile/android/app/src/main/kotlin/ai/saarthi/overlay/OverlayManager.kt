package ai.saarthi.overlay

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator

/**
 * OverlayManager — manages Guided Mode's strictly TWO TYPE_ACCESSIBILITY_OVERLAY windows:
 * 1. HighlightCanvasView: full-screen pass-through spotlight scrim (~40% black with target cut-out),
 *    4dp golden pulsing box (12dp radius, 8dp padding, min 48x48dp), dark-outlined filled arrow
 *    auto-placed on the side with most free space (or off-screen scroll indicator / ✓ tick).
 * 2. StepCardView: WRAP_CONTENT top banner below status bar (flips smoothly over 250ms to bottom
 *    on target collision, FLAG_NOT_FOCUSABLE so keyboard never closes).
 *
 * Outside Guided Mode, shows MicBubbleView (60dp draggable Saarthi orb); hidden automatically during
 * active Guided Mode so strictly 2 overlay windows exist.
 */
class OverlayManager(private val context: Context) {

    enum class OffScreenDirection { NONE, UP, DOWN }

    companion object {
        fun computeSpotlightBoxSize(
            paddedWidthPx: Float,
            paddedHeightPx: Float,
            density: Float,
        ): Pair<Float, Float> {
            val minSize = 48f * density
            return Pair(maxOf(paddedWidthPx, minSize), maxOf(paddedHeightPx, minSize))
        }
    }

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var highlightView: HighlightCanvasView? = null
    private var stepCardView: StepCardView? = null
    private var stepCardParams: WindowManager.LayoutParams? = null
    private var micBubbleView: MicBubbleView? = null
    private var micBubbleParams: WindowManager.LayoutParams? = null
    private var bannerAnimator: ValueAnimator? = null
    private var lastBannerPosition: CardPlacement.Position? = null
    private var userManualFlip: CardPlacement.Position? = null
    private var lastFlipStepIndex: Int = -1

    private fun overlayWindowType(): Int {
        return if (context is AccessibilityService) {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        }
    }

    fun canDrawOverlays(): Boolean {
        return context is AccessibilityService || Settings.canDrawOverlays(context)
    }

    fun showFloatingBubble(
        onTap: () -> Unit,
        state: MicBubbleView.BubbleState = MicBubbleView.BubbleState.IDLE,
    ) {
        if (!canDrawOverlays()) return
        mainHandler.post {
            val bubble = micBubbleView ?: MicBubbleView(
                context = context,
                onTap = onTap,
                onDragBy = { dx, dy -> moveBubble(dx, dy) },
            ).also { view ->
                val metrics = readDisplayBoundsAndInsets()
                val density = context.resources.displayMetrics.density
                val sizePx = (60 * density).toInt()
                val params = WindowManager.LayoutParams(
                    sizePx,
                    sizePx,
                    overlayWindowType(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT,
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    x = (metrics.screenWidth - metrics.insets.cutoutRight - sizePx - 16f * density).toInt()
                    y = (metrics.screenHeight * 0.42f).toInt()
                }
                runCatching {
                    windowManager.addView(view, params)
                    micBubbleView = view
                    micBubbleParams = params
                }
            }
            bubble.setState(state)
        }
    }

    fun hideFloatingBubble() {
        mainHandler.post { removeFloatingBubbleNow() }
    }

    private fun removeFloatingBubbleNow() {
        micBubbleView?.let { runCatching { windowManager.removeView(it) } }
        micBubbleView = null
        micBubbleParams = null
    }

    private fun moveBubble(dx: Int, dy: Int) {
        val view = micBubbleView ?: return
        val params = micBubbleParams ?: return
        val metrics = readDisplayBoundsAndInsets()
        params.x = (params.x + dx).coerceIn(0, (metrics.screenWidth - view.width).toInt().coerceAtLeast(0))
        params.y = (params.y + dy).coerceIn(0, (metrics.screenHeight - view.height).toInt().coerceAtLeast(0))
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    fun showStep(
        stepIndex: Int,
        stepTotal: Int,
        captionText: String,
        targetBoundsPx: RectF?,
        targetCalloutText: String? = null,
        language: String = "en",
        noticeText: String? = null,
        isHold: Boolean = false,
        isCompletion: Boolean = false,
        offScreenDirection: OffScreenDirection = OffScreenDirection.NONE,
        strongPulse: Boolean = false,
        showTick: Boolean = false,
        keyboardVisible: Boolean = false,
        keyboardTopPx: Float? = null,
        onRepeat: () -> Unit,
        onBack: () -> Unit,
        onStop: () -> Unit,
        onCardTap: (() -> Unit)? = null,
        options: List<String> = emptyList(),
        onOptionSelected: ((String) -> Unit)? = null,
        targetRegionHint: String? = null,
    ) {
        if (!canDrawOverlays()) return
        mainHandler.post {
            // Strictly two windows in Guided Mode: remove floating orb if present.
            removeFloatingBubbleNow()

            val metrics = readDisplayBoundsAndInsets()
            val screenW = metrics.screenWidth
            val screenH = metrics.screenHeight
            val insets = metrics.insets
            val density = context.resources.displayMetrics.density
            val margin12 = (12f * density)
            val bannerWidthPx = (screenW - insets.cutoutLeft - insets.cutoutRight - margin12 * 2f)
                .toInt()
                .coerceAtLeast((220 * density).toInt())

            val card = stepCardView ?: StepCardView(context, onRepeat, onBack, onStop).also { v ->
                val params = WindowManager.LayoutParams(
                    bannerWidthPx,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    overlayWindowType(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT,
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    x = (insets.cutoutLeft + margin12).toInt()
                    y = (maxOf(insets.statusBarTop, insets.cutoutTop) + 8f * density).toInt()
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        layoutInDisplayCutoutMode =
                            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
                }
                runCatching {
                    windowManager.addView(v, params)
                    stepCardView = v
                    stepCardParams = params
                }
            }
            if (lastFlipStepIndex != stepIndex) {
                lastFlipStepIndex = stepIndex
                userManualFlip = null
            }
            card.updateCallbacks(
                onRepeat = onRepeat,
                onBack = onBack,
                onStop = onStop,
                onCardTap = onCardTap,
                onFlipCard = {
                    val curPos = lastBannerPosition ?: CardPlacement.Position.TOP
                    userManualFlip = if (curPos == CardPlacement.Position.TOP) {
                        CardPlacement.Position.BOTTOM
                    } else {
                        CardPlacement.Position.TOP
                    }
                    showStep(
                        stepIndex = stepIndex,
                        stepTotal = stepTotal,
                        captionText = captionText,
                        targetBoundsPx = targetBoundsPx,
                        targetCalloutText = targetCalloutText,
                        language = language,
                        noticeText = noticeText,
                        isHold = isHold,
                        isCompletion = isCompletion,
                        offScreenDirection = offScreenDirection,
                        strongPulse = strongPulse,
                        showTick = showTick,
                        keyboardVisible = keyboardVisible,
                        keyboardTopPx = keyboardTopPx,
                        onRepeat = onRepeat,
                        onBack = onBack,
                        onStop = onStop,
                        onCardTap = onCardTap,
                        options = options,
                        onOptionSelected = onOptionSelected,
                        targetRegionHint = targetRegionHint,
                    )
                },
            )
            card.bind(
                stepIndex = stepIndex,
                stepTotal = stepTotal,
                captionText = captionText,
                language = language,
                noticeText = noticeText,
                isHold = isHold,
                isCompletion = isCompletion,
            )
            card.bindOptions(options, onOptionSelected)

            card.measure(
                View.MeasureSpec.makeMeasureSpec(bannerWidthPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            val measuredBannerH = card.measuredHeight.toFloat().coerceAtLeast(108f * density)
            val isTopHint = CardPlacement.inferTopRegionTarget(targetRegionHint, captionText)
            val preferBottom = if (userManualFlip != null) {
                userManualFlip == CardPlacement.Position.BOTTOM
            } else {
                isTopHint
            }
            val effectiveTarget = if (targetBoundsPx != null && !isHold && !isCompletion) {
                CardPlacement.RectF(
                    targetBoundsPx.left,
                    targetBoundsPx.top,
                    targetBoundsPx.right,
                    targetBoundsPx.bottom,
                )
            } else if (isTopHint && !isHold && !isCompletion) {
                // Keep top app-bar targets uncovered even before target bounds resolve or during recovery.
                CardPlacement.RectF(0f, insets.statusBarTop, screenW.toFloat(), insets.statusBarTop + 120f * density)
            } else {
                CardPlacement.RectF(screenW / 2f, screenH * 0.7f, screenW / 2f + 1f, screenH * 0.7f + 1f)
            }

            val placement = CardPlacement.computeBannerPlacement(
                screenWidth = screenW,
                screenHeight = screenH,
                targetInScreen = effectiveTarget,
                bannerHeight = measuredBannerH,
                insets = insets,
                horizontalMarginPx = margin12,
                topGapPx = 8f * density,
                bottomGapPx = 12f * density,
                collisionPaddingPx = 52f * density,
                keyboardVisible = keyboardVisible,
                keyboardTopScreenY = keyboardTopPx ?: screenH,
                preferBottom = preferBottom,
            )

            val animEnabled = !areAnimationsRemoved()
            val targetBannerX = placement.cardRect.left.toInt()
            val targetBannerY = placement.cardRect.top.toInt()
            stepCardParams?.let { params ->
                params.width = bannerWidthPx
                params.x = targetBannerX
                val shouldAnimateMove = animEnabled &&
                    lastBannerPosition != null &&
                    lastBannerPosition != placement.position &&
                    params.y != targetBannerY
                lastBannerPosition = placement.position

                if (shouldAnimateMove) {
                    bannerAnimator?.cancel()
                    bannerAnimator = ValueAnimator.ofInt(params.y, targetBannerY).apply {
                        duration = 250L
                        interpolator = DecelerateInterpolator()
                        addUpdateListener { anim ->
                            val curParams = stepCardParams ?: return@addUpdateListener
                            val curCard = stepCardView ?: return@addUpdateListener
                            curParams.y = anim.animatedValue as Int
                            runCatching { windowManager.updateViewLayout(curCard, curParams) }
                        }
                        start()
                    }
                } else {
                    bannerAnimator?.cancel()
                    params.y = targetBannerY
                    runCatching { windowManager.updateViewLayout(card, params) }
                }
            }

            val finalBannerRect = CardPlacement.RectF(
                placement.cardRect.left,
                placement.cardRect.top,
                placement.cardRect.right,
                placement.cardRect.top + measuredBannerH,
            )

            // 2. Highlight layer (full-screen pass-through)
            val shouldShowHighlightWindow = !isHold && !isCompletion &&
                (targetBoundsPx != null || offScreenDirection != OffScreenDirection.NONE)
            if (shouldShowHighlightWindow) {
                val hv = highlightView ?: HighlightCanvasView(context).also { v ->
                    val flags = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                    val params = WindowManager.LayoutParams(
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.MATCH_PARENT,
                        overlayWindowType(),
                        flags,
                        PixelFormat.TRANSLUCENT,
                    ).apply {
                        gravity = Gravity.TOP or Gravity.START
                        x = 0
                        y = 0
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            layoutInDisplayCutoutMode =
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                                } else {
                                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                                }
                        }
                    }
                    runCatching {
                        windowManager.addView(v, params)
                        highlightView = v
                    }
                }
                hv.updateState(
                    screenTarget = targetBoundsPx,
                    screenWidth = screenW,
                    screenHeight = screenH,
                    insets = insets,
                    bannerInScreen = finalBannerRect,
                    offScreenDirection = offScreenDirection,
                    calloutText = targetCalloutText.orEmpty(),
                    animationsEnabled = animEnabled,
                    strongPulse = strongPulse,
                    showTick = showTick,
                    keyboardVisible = keyboardVisible,
                    keyboardTopScreenY = keyboardTopPx ?: screenH,
                )
            } else {
                removeHighlightNow()
            }
        }
    }

    fun showSuccessTick(onComplete: () -> Unit) {
        if (!canDrawOverlays()) {
            onComplete()
            return
        }
        mainHandler.post {
            highlightView?.showTickMode()
            mainHandler.postDelayed(onComplete, 400L)
        }
    }

    fun hideHighlight() {
        mainHandler.post { removeHighlightNow() }
    }

    /** Immediately removes the highlight on window-state transitions without waiting for settle. */
    fun clearHighlightInstant() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            removeHighlightNow()
        } else {
            mainHandler.post { removeHighlightNow() }
        }
    }

    private fun removeHighlightNow() {
        highlightView?.let { v ->
            v.cancelAnimations()
            runCatching { windowManager.removeView(v) }
            highlightView = null
        }
    }

    fun hideStepCard() {
        mainHandler.post { removeStepCardNow() }
    }

    private fun removeStepCardNow() {
        bannerAnimator?.cancel()
        bannerAnimator = null
        lastBannerPosition = null
        userManualFlip = null
        lastFlipStepIndex = -1
        stepCardView?.let { v ->
            runCatching { windowManager.removeView(v) }
            stepCardView = null
            stepCardParams = null
        }
    }

    fun stopGuidanceAndRestoreBubble(onBubbleTap: () -> Unit) {
        mainHandler.post {
            removeHighlightNow()
            removeStepCardNow()
            showFloatingBubble(onTap = onBubbleTap, state = MicBubbleView.BubbleState.IDLE)
        }
    }

    fun hideAll() {
        mainHandler.post {
            removeHighlightNow()
            removeStepCardNow()
            removeFloatingBubbleNow()
        }
    }

    private fun areAnimationsRemoved(): Boolean {
        val scale = Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1.0f,
        )
        return scale == 0f
    }

    private data class DisplayBoundsAndInsets(
        val screenWidth: Float,
        val screenHeight: Float,
        val insets: CardPlacement.Insets,
    )

    private fun readDisplayBoundsAndInsets(): DisplayBoundsAndInsets {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = windowManager.currentWindowMetrics
            val b = metrics.bounds
            val wi = metrics.windowInsets
            val sys = wi.getInsetsIgnoringVisibility(
                WindowInsets.Type.statusBars() or
                    WindowInsets.Type.navigationBars() or
                    WindowInsets.Type.displayCutout(),
            )
            val gesture = wi.getInsetsIgnoringVisibility(WindowInsets.Type.systemGestures())
            val cutout = wi.displayCutout
            return DisplayBoundsAndInsets(
                screenWidth = b.width().toFloat().coerceAtLeast(1f),
                screenHeight = b.height().toFloat().coerceAtLeast(1f),
                insets = CardPlacement.Insets(
                    statusBarTop = sys.top.toFloat(),
                    cutoutTop = (cutout?.safeInsetTop ?: 0).toFloat(),
                    cutoutLeft = (cutout?.safeInsetLeft ?: 0).toFloat(),
                    cutoutRight = (cutout?.safeInsetRight ?: 0).toFloat(),
                    gestureBottom = maxOf(sys.bottom, gesture.bottom).toFloat(),
                ),
            )
        }
        val dm = context.resources.displayMetrics
        val statusRes = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        val statusPx = if (statusRes > 0) context.resources.getDimensionPixelSize(statusRes).toFloat() else 0f
        val navRes = context.resources.getIdentifier("navigation_bar_height", "dimen", "android")
        val navPx = if (navRes > 0) context.resources.getDimensionPixelSize(navRes).toFloat() else 0f
        return DisplayBoundsAndInsets(
            screenWidth = dm.widthPixels.toFloat().coerceAtLeast(1f),
            screenHeight = dm.heightPixels.toFloat().coerceAtLeast(1f),
            insets = CardPlacement.Insets(
                statusBarTop = statusPx,
                gestureBottom = navPx,
            ),
        )
    }

    private class HighlightCanvasView(context: Context) : View(context) {
        private var screenTarget: RectF? = null
        private var screenWidth: Float = context.resources.displayMetrics.widthPixels.toFloat()
        private var screenHeight: Float = context.resources.displayMetrics.heightPixels.toFloat()
        private var insets: CardPlacement.Insets = CardPlacement.Insets()
        private var bannerInScreen: CardPlacement.RectF? = null
        private var offScreenDirection: OffScreenDirection = OffScreenDirection.NONE
        private var animationsEnabled: Boolean = true
        private var strongPulse: Boolean = false
        private var showTick: Boolean = false
        private var keyboardVisible: Boolean = false
        private var keyboardTopScreenY: Float = screenHeight

        private val density = context.resources.displayMetrics.density
        private val locationBuf = IntArray(2)

        private var pulseScale: Float = 1f
        private var bounceFraction: Float = 0f
        private var pulseAnimator: ValueAnimator? = null
        private var bounceAnimator: ValueAnimator? = null
        private var activeStrongPulse: Boolean = false

        private val scrimPaint = Paint().apply {
            style = Paint.Style.FILL
            color = Color.argb(102, 0, 0, 0) // ~40% black spotlight scrim
        }
        private val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        }
        private val darkOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.parseColor("#2B1B10")
            strokeWidth = 6.5f * density
            strokeJoin = Paint.Join.ROUND
        }
        private val goldenStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.parseColor("#FFB300")
            strokeWidth = 4f * density
            strokeJoin = Paint.Join.ROUND
        }
        private val tickCirclePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#2E7D32")
        }
        private val tickMarkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.WHITE
            strokeWidth = 4.5f * density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val arrowOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.parseColor("#2B1B10")
            strokeWidth = 4.5f * density
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        private val arrowFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#FFB300")
        }

        init {
            setLayerType(LAYER_TYPE_HARDWARE, null)
        }

        fun updateState(
            screenTarget: RectF?,
            screenWidth: Float,
            screenHeight: Float,
            insets: CardPlacement.Insets,
            bannerInScreen: CardPlacement.RectF?,
            offScreenDirection: OffScreenDirection,
            @Suppress("UNUSED_PARAMETER") calloutText: String,
            animationsEnabled: Boolean,
            strongPulse: Boolean,
            showTick: Boolean,
            keyboardVisible: Boolean,
            keyboardTopScreenY: Float,
        ) {
            this.screenTarget = screenTarget?.let { RectF(it) }
            this.screenWidth = screenWidth
            this.screenHeight = screenHeight
            this.insets = insets
            this.bannerInScreen = bannerInScreen
            this.offScreenDirection = offScreenDirection
            this.animationsEnabled = animationsEnabled
            this.strongPulse = strongPulse
            this.showTick = showTick
            this.keyboardVisible = keyboardVisible
            this.keyboardTopScreenY = keyboardTopScreenY
            ensureAnimators()
            invalidate()
        }

        fun showTickMode() {
            showTick = true
            pulseAnimator?.cancel()
            bounceAnimator?.cancel()
            pulseScale = 1f
            bounceFraction = 0f
            invalidate()
        }

        fun cancelAnimations() {
            pulseAnimator?.cancel()
            pulseAnimator = null
            bounceAnimator?.cancel()
            bounceAnimator = null
        }

        override fun onDetachedFromWindow() {
            cancelAnimations()
            super.onDetachedFromWindow()
        }

        private fun ensureAnimators() {
            if (!animationsEnabled || showTick) {
                cancelAnimations()
                pulseScale = 1f
                bounceFraction = 0f
                return
            }
            if (pulseAnimator == null || activeStrongPulse != strongPulse) {
                pulseAnimator?.cancel()
                activeStrongPulse = strongPulse
                val maxScale = if (strongPulse) 1.12f else 1.06f
                val durMs = if (strongPulse) 750L else 1200L
                pulseAnimator = ValueAnimator.ofFloat(1.0f, maxScale).apply {
                    duration = durMs
                    repeatCount = ValueAnimator.INFINITE
                    repeatMode = ValueAnimator.REVERSE
                    interpolator = AccelerateDecelerateInterpolator()
                    addUpdateListener {
                        pulseScale = it.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
            }
            if (bounceAnimator == null) {
                bounceAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 900L
                    repeatCount = ValueAnimator.INFINITE
                    repeatMode = ValueAnimator.REVERSE
                    interpolator = AccelerateDecelerateInterpolator()
                    addUpdateListener {
                        bounceFraction = it.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)

            getLocationOnScreen(locationBuf)
            val originX = locationBuf[0].toFloat()
            val originY = locationBuf[1].toFloat()

            val safe = CardPlacement.computeSafeBounds(
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                overlayOriginX = originX,
                overlayOriginY = originY,
                insets = insets,
                keyboardVisible = keyboardVisible,
                keyboardTopScreenY = keyboardTopScreenY,
            )

            val bannerOverlay = bannerInScreen?.let {
                CardPlacement.mapScreenRectToOverlay(it, originX, originY)
            }

            if (screenTarget == null && offScreenDirection != OffScreenDirection.NONE) {
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)
                drawOffScreenEdgeArrow(canvas, safe, bannerOverlay)
                return
            }

            val rawTarget = screenTarget ?: return
            val mapped = CardPlacement.mapScreenRectToOverlay(
                CardPlacement.RectF(rawTarget.left, rawTarget.top, rawTarget.right, rawTarget.bottom),
                originX,
                originY,
            )

            val pad = 8f * density
            val (boxW, boxH) = computeSpotlightBoxSize(
                mapped.right - mapped.left + pad * 2f,
                mapped.bottom - mapped.top + pad * 2f,
                density,
            )
            val cx = (mapped.left + mapped.right) / 2f
            val cy = (mapped.top + mapped.bottom) / 2f

            val baseBox = RectF(cx - boxW / 2f, cy - boxH / 2f, cx + boxW / 2f, cy + boxH / 2f)
            val pulsedHalfW = (baseBox.width() * pulseScale) / 2f
            val pulsedHalfH = (baseBox.height() * pulseScale) / 2f
            val pulsedBox = RectF(cx - pulsedHalfW, cy - pulsedHalfH, cx + pulsedHalfW, cy + pulsedHalfH)
            val radius = 12f * density

            // 1. 40% dimmed spotlight scrim with clear target cut-out
            val layer = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)
            canvas.drawRoundRect(pulsedBox, radius, radius, clearPaint)
            canvas.restoreToCount(layer)

            // 2. Crisp dark-outlined 4dp golden highlight border
            canvas.drawRoundRect(pulsedBox, radius, radius, darkOutlinePaint)
            goldenStrokePaint.color = Color.parseColor(if (showTick) "#66BB6A" else "#FFD54F")
            canvas.drawRoundRect(pulsedBox, radius, radius, goldenStrokePaint)

            if (showTick) {
                drawCenterTick(canvas, cx, cy)
                return
            }

            // 3. Filled 40dp dark-outlined golden arrow on the side with most free space
            val arrowSizePx = 40f * density
            val gapPx = 8f * density
            val bounceAmpPx = 7f * density
            val placement = CardPlacement.chooseArrowSide(
                safeBounds = safe,
                targetBox = CardPlacement.RectF(pulsedBox.left, pulsedBox.top, pulsedBox.right, pulsedBox.bottom),
                bannerRect = bannerOverlay,
                arrowSizePx = arrowSizePx,
                gapPx = gapPx,
                bounceHeadroomPx = bounceAmpPx,
            )
            val shiftPx = bounceFraction * bounceAmpPx
            drawFilledArrow(canvas, placement, shiftPx)
        }

        private fun drawCenterTick(canvas: Canvas, cx: Float, cy: Float) {
            val circleR = 18f * density
            canvas.drawCircle(cx, cy, circleR, tickCirclePaint)
            val p = Path().apply {
                moveTo(cx - 8f * density, cy + 1f * density)
                lineTo(cx - 2f * density, cy + 7f * density)
                lineTo(cx + 9f * density, cy - 6f * density)
            }
            canvas.drawPath(p, tickMarkPaint)
        }

        private fun drawOffScreenEdgeArrow(
            canvas: Canvas,
            safe: CardPlacement.RectF,
            banner: CardPlacement.RectF?,
        ) {
            val sizePx = 42f * density
            val shiftPx = bounceFraction * (7f * density)
            val cx = (safe.left + safe.right) / 2f
            val path = Path()
            if (offScreenDirection == OffScreenDirection.DOWN) {
                val baseBottom = safe.bottom - 18f * density + shiftPx
                val tipY = baseBottom
                val shaftTop = tipY - sizePx
                buildFilledArrowPath(path, CardPlacement.ArrowSide.ABOVE, cx, tipY, cx, shaftTop, sizePx)
            } else {
                val bannerBottom = if (banner != null && banner.top < safe.top + 250f * density) banner.bottom else safe.top
                val tipY = bannerBottom + 16f * density - shiftPx
                val shaftBottom = tipY + sizePx
                buildFilledArrowPath(path, CardPlacement.ArrowSide.BELOW, cx, tipY, cx, shaftBottom, sizePx)
            }
            canvas.drawPath(path, arrowOutlinePaint)
            canvas.drawPath(path, arrowFillPaint)
        }

        private fun drawFilledArrow(
            canvas: Canvas,
            placement: CardPlacement.ArrowPlacement,
            shiftTowardTargetPx: Float,
        ) {
            val b = placement.bounds
            val path = Path()
            when (placement.side) {
                CardPlacement.ArrowSide.BELOW -> {
                    val tipY = b.top - shiftTowardTargetPx
                    val tailY = b.bottom - shiftTowardTargetPx
                    buildFilledArrowPath(path, CardPlacement.ArrowSide.BELOW, b.centerX(), tipY, b.centerX(), tailY, b.bottom - b.top)
                }
                CardPlacement.ArrowSide.ABOVE -> {
                    val tipY = b.bottom + shiftTowardTargetPx
                    val tailY = b.top + shiftTowardTargetPx
                    buildFilledArrowPath(path, CardPlacement.ArrowSide.ABOVE, b.centerX(), tipY, b.centerX(), tailY, b.bottom - b.top)
                }
                CardPlacement.ArrowSide.RIGHT -> {
                    val tipX = b.left - shiftTowardTargetPx
                    val tailX = b.right - shiftTowardTargetPx
                    buildFilledArrowPath(path, CardPlacement.ArrowSide.RIGHT, tipX, b.centerY(), tailX, b.centerY(), b.right - b.left)
                }
                CardPlacement.ArrowSide.LEFT -> {
                    val tipX = b.right + shiftTowardTargetPx
                    val tailX = b.left + shiftTowardTargetPx
                    buildFilledArrowPath(path, CardPlacement.ArrowSide.LEFT, tipX, b.centerY(), tailX, b.centerY(), b.right - b.left)
                }
            }
            canvas.drawPath(path, arrowOutlinePaint)
            canvas.drawPath(path, arrowFillPaint)
        }

        private fun CardPlacement.RectF.centerX(): Float = (left + right) / 2f
        private fun CardPlacement.RectF.centerY(): Float = (top + bottom) / 2f

        private fun buildFilledArrowPath(
            out: Path,
            side: CardPlacement.ArrowSide,
            tipX: Float,
            tipY: Float,
            tailX: Float,
            tailY: Float,
            sizePx: Float,
        ) {
            out.reset()
            val headSpan = sizePx * 0.50f
            val halfHeadW = sizePx * 0.42f
            val halfShaftW = sizePx * 0.16f

            when (side) {
                CardPlacement.ArrowSide.BELOW -> {
                    // Points UP toward target above
                    val neckY = tipY + headSpan
                    out.moveTo(tipX, tipY)
                    out.lineTo(tipX + halfHeadW, neckY)
                    out.lineTo(tipX + halfShaftW, neckY)
                    out.lineTo(tipX + halfShaftW, tailY)
                    out.lineTo(tipX - halfShaftW, tailY)
                    out.lineTo(tipX - halfShaftW, neckY)
                    out.lineTo(tipX - halfHeadW, neckY)
                    out.close()
                }
                CardPlacement.ArrowSide.ABOVE -> {
                    // Points DOWN toward target below
                    val neckY = tipY - headSpan
                    out.moveTo(tipX, tipY)
                    out.lineTo(tipX + halfHeadW, neckY)
                    out.lineTo(tipX + halfShaftW, neckY)
                    out.lineTo(tipX + halfShaftW, tailY)
                    out.lineTo(tipX - halfShaftW, tailY)
                    out.lineTo(tipX - halfShaftW, neckY)
                    out.lineTo(tipX - halfHeadW, neckY)
                    out.close()
                }
                CardPlacement.ArrowSide.RIGHT -> {
                    // Points LEFT toward target on left
                    val neckX = tipX + headSpan
                    out.moveTo(tipX, tipY)
                    out.lineTo(neckX, tipY + halfHeadW)
                    out.lineTo(neckX, tipY + halfShaftW)
                    out.lineTo(tailX, tipY + halfShaftW)
                    out.lineTo(tailX, tipY - halfShaftW)
                    out.lineTo(neckX, tipY - halfShaftW)
                    out.lineTo(neckX, tipY - halfHeadW)
                    out.close()
                }
                CardPlacement.ArrowSide.LEFT -> {
                    // Points RIGHT toward target on right
                    val neckX = tipX - headSpan
                    out.moveTo(tipX, tipY)
                    out.lineTo(neckX, tipY + halfHeadW)
                    out.lineTo(neckX, tipY + halfShaftW)
                    out.lineTo(tailX, tipY + halfShaftW)
                    out.lineTo(tailX, tipY - halfShaftW)
                    out.lineTo(neckX, tipY - halfShaftW)
                    out.lineTo(neckX, tipY - halfHeadW)
                    out.close()
                }
            }
        }
    }
}
