package ai.saarthi.overlay

import ai.saarthi.circle.CircleSelectionView
import ai.saarthi.circle.SelectionPoint
import ai.saarthi.circle.SelectionShape
import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import kotlin.math.abs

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

    /** SWIPE_BACK: gesture-navigation Back hint (animated swipe from the left edge). */
    enum class OffScreenDirection { NONE, UP, DOWN, SWIPE_BACK }

    companion object {
        @Volatile
        var debugCalibrationEnabled: Boolean = false

        fun computeSpotlightBoxSize(
            paddedWidthPx: Float,
            paddedHeightPx: Float,
            density: Float,
        ): Pair<Float, Float> {
            val minSize = 48f * density
            return Pair(maxOf(paddedWidthPx, minSize), maxOf(paddedHeightPx, minSize))
        }

        /**
         * Returns true when two target rects match within a small pixel jitter tolerance
         * so scroll settling does not restart the cursor flight animation.
         */
        fun isSameTargetRect(
            a: CardPlacement.RectF?,
            b: CardPlacement.RectF?,
            tolerancePx: Float = 1.5f,
        ): Boolean {
            if (a == null || b == null) return false
            return abs(a.left - b.left) <= tolerancePx &&
                abs(a.top - b.top) <= tolerancePx &&
                abs(a.right - b.right) <= tolerancePx &&
                abs(a.bottom - b.bottom) <= tolerancePx
        }
    }

    private data class BannerLayoutKey(
        val stepIndex: Int,
        val stepTotal: Int,
        val captionText: String,
        val language: String,
        val noticeText: String?,
        val isHold: Boolean,
        val isCompletion: Boolean,
        val options: List<String>,
        val keyboardVisible: Boolean,
        val keyboardTopPx: Float?,
        val userManualFlip: CardPlacement.Position?,
        val targetRegionHint: String?,
        val screenWidth: Float,
        val screenHeight: Float,
        val targetRect: CardPlacement.RectF?,
    ) {
        fun matches(other: BannerLayoutKey): Boolean {
            if (stepIndex != other.stepIndex ||
                stepTotal != other.stepTotal ||
                captionText != other.captionText ||
                language != other.language ||
                noticeText != other.noticeText ||
                isHold != other.isHold ||
                isCompletion != other.isCompletion ||
                options != other.options ||
                keyboardVisible != other.keyboardVisible ||
                keyboardTopPx != other.keyboardTopPx ||
                userManualFlip != other.userManualFlip ||
                targetRegionHint != other.targetRegionHint ||
                screenWidth != other.screenWidth ||
                screenHeight != other.screenHeight
            ) {
                return false
            }
            val a = targetRect
            val b = other.targetRect
            return (a == null && b == null) || isSameTargetRect(a, b, tolerancePx = 2.5f)
        }
    }

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private inline fun runOnMainImmediate(crossinline block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post { block() }
        }
    }

    private var highlightView: HighlightCanvasView? = null
    private var stepCardView: StepCardView? = null
    private var stepCardParams: WindowManager.LayoutParams? = null
    private var micBubbleView: MicBubbleView? = null
    private var micBubbleParams: WindowManager.LayoutParams? = null
    private var circleSelectionView: CircleSelectionView? = null
    private var bannerAnimator: ValueAnimator? = null
    private var lastBannerPosition: CardPlacement.Position? = null
    private var lastBannerKey: BannerLayoutKey? = null
    private var lastBannerRect: CardPlacement.RectF? = null
    private var userManualFlip: CardPlacement.Position? = null
    private var lastFlipStepIndex: Int = -1
    private var currentUiState: AssistantUiState = AssistantUiState.COLLAPSED
    private var currentRmsLevel: Float = 0f
    private var lastHomeScreenX: Float? = null
    private var lastHomeScreenY: Float? = null

    fun uiState(): AssistantUiState = currentUiState

    fun setUiState(state: AssistantUiState) {
        currentUiState = state
        mainHandler.post {
            stepCardView?.setVoiceUiState(state, currentRmsLevel)
            val bubbleState = when (state) {
                AssistantUiState.LISTENING -> MicBubbleView.BubbleState.LISTENING
                AssistantUiState.THINKING -> MicBubbleView.BubbleState.THINKING
                AssistantUiState.SPEAKING -> MicBubbleView.BubbleState.SPEAKING
                else -> MicBubbleView.BubbleState.IDLE
            }
            micBubbleView?.setState(bubbleState)
        }
    }

    fun setRmsLevel(level: Float) {
        currentRmsLevel = level.coerceIn(0f, 1f)
        mainHandler.post {
            micBubbleView?.setRmsLevel(currentRmsLevel)
            stepCardView?.setVoiceUiState(currentUiState, currentRmsLevel)
        }
    }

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
        onLongPress: (() -> Unit)? = null,
    ) {
        if (!canDrawOverlays()) return
        currentUiState = when (state) {
            MicBubbleView.BubbleState.LISTENING -> AssistantUiState.LISTENING
            MicBubbleView.BubbleState.THINKING -> AssistantUiState.THINKING
            MicBubbleView.BubbleState.SPEAKING -> AssistantUiState.SPEAKING
            MicBubbleView.BubbleState.IDLE -> AssistantUiState.COLLAPSED
        }
        mainHandler.post {
            val bubble = micBubbleView ?: MicBubbleView(
                context = context,
                onTap = onTap,
                onDragBy = { dx, dy -> moveBubble(dx, dy) },
                onDragEnd = { snapBubbleToSafeEdge() },
                onLongPress = onLongPress,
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
                lastHomeScreenX = params.x + sizePx / 2f
                lastHomeScreenY = params.y + sizePx / 2f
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
        currentUiState = AssistantUiState.DRAGGING
        val metrics = readDisplayBoundsAndInsets()
        val safe = CardPlacement.computeSafeBounds(
            screenWidth = metrics.screenWidth,
            screenHeight = metrics.screenHeight,
            overlayOriginX = 0f,
            overlayOriginY = 0f,
            insets = metrics.insets,
        )
        val (clampedX, clampedY) = AssistantPlacement.clamp(
            x = params.x + dx,
            y = params.y + dy,
            w = view.width.coerceAtLeast(1),
            h = view.height.coerceAtLeast(1),
            safe = safe,
        )
        params.x = clampedX
        params.y = clampedY
        lastHomeScreenX = params.x + view.width / 2f
        lastHomeScreenY = params.y + view.height / 2f
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    private fun snapBubbleToSafeEdge() {
        val view = micBubbleView ?: return
        val params = micBubbleParams ?: return
        val metrics = readDisplayBoundsAndInsets()
        val density = context.resources.displayMetrics.density
        val safe = CardPlacement.computeSafeBounds(
            screenWidth = metrics.screenWidth,
            screenHeight = metrics.screenHeight,
            overlayOriginX = 0f,
            overlayOriginY = 0f,
            insets = metrics.insets,
        )
        params.x = AssistantPlacement.snapX(params.x, view.width.coerceAtLeast(1), safe, density)
        val (_, clampedY) = AssistantPlacement.clamp(params.x, params.y, view.width.coerceAtLeast(1), view.height.coerceAtLeast(1), safe)
        params.y = clampedY
        lastHomeScreenX = params.x + view.width / 2f
        lastHomeScreenY = params.y + view.height / 2f
        currentUiState = AssistantUiState.COLLAPSED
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
        onNext: (() -> Unit)? = null,
        onCardTap: (() -> Unit)? = null,
        options: List<String> = emptyList(),
        onOptionSelected: ((String) -> Unit)? = null,
        targetRegionHint: String? = null,
        softRing: Boolean = false,
    ) {
        if (!canDrawOverlays()) return
        if (isHold || isCompletion) {
            currentUiState = AssistantUiState.EXPANDED
        } else if (currentUiState != AssistantUiState.SPEAKING && currentUiState != AssistantUiState.LISTENING) {
            currentUiState = AssistantUiState.GUIDING
        }
        runOnMainImmediate {
            // Strictly two windows in Guided Mode: remove floating orb if present.
            removeFloatingBubbleNow()

            val metrics = readDisplayBoundsAndInsets()
            val screenW = metrics.screenWidth
            val screenH = metrics.screenHeight
            val insets = metrics.insets
            val density = context.resources.displayMetrics.density
            val margin16 = (16f * density)
            val usableW = (screenW - insets.cutoutLeft - insets.cutoutRight - margin16 * 2f)
                .coerceAtLeast(220f * density)
            val bannerWidthPx = minOf(usableW, 340f * density).toInt()
            val centeredMarginPx = ((screenW - bannerWidthPx) / 2f).coerceAtLeast(insets.cutoutLeft + margin16)

            val createdNewCard = stepCardView == null
            val card = stepCardView ?: StepCardView(context, onRepeat, onBack, onStop, onNext).also { v ->
                val params = WindowManager.LayoutParams(
                    bannerWidthPx,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    overlayWindowType(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT,
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    x = centeredMarginPx.toInt()
                    y = (screenH - insets.gestureBottom - 160f * density).toInt().coerceAtLeast(0)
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
                onNext = onNext,
                onCardTap = onCardTap,
                onFlipCard = {
                    val curPos = lastBannerPosition ?: CardPlacement.Position.BOTTOM
                    userManualFlip = if (curPos == CardPlacement.Position.BOTTOM) {
                        CardPlacement.Position.TOP
                    } else {
                        CardPlacement.Position.BOTTOM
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
                        onNext = onNext,
                        onCardTap = onCardTap,
                        options = options,
                        onOptionSelected = onOptionSelected,
                        targetRegionHint = targetRegionHint,
                    )
                },
            )
            card.setVoiceUiState(currentUiState, currentRmsLevel)

            val animEnabled = !areAnimationsRemoved() && !ai.saarthi.resolve.GuidanceConfig.reducedMotion
            val candidateKey = BannerLayoutKey(
                stepIndex = stepIndex,
                stepTotal = stepTotal,
                captionText = captionText,
                language = language,
                noticeText = noticeText,
                isHold = isHold,
                isCompletion = isCompletion,
                options = options,
                keyboardVisible = keyboardVisible,
                keyboardTopPx = keyboardTopPx,
                userManualFlip = userManualFlip,
                targetRegionHint = targetRegionHint,
                screenWidth = screenW,
                screenHeight = screenH,
                targetRect = targetBoundsPx?.let {
                    CardPlacement.RectF(it.left, it.top, it.right, it.bottom)
                },
            )
            val cachedBannerRect = lastBannerRect
            val cachedPosition = lastBannerPosition
            val canReuseBannerLayout = !createdNewCard &&
                cachedBannerRect != null &&
                cachedPosition != null &&
                lastBannerKey?.matches(candidateKey) == true

            val finalBannerRect: CardPlacement.RectF
            val activePosition: CardPlacement.Position
            if (canReuseBannerLayout) {
                finalBannerRect = cachedBannerRect!!
                activePosition = cachedPosition!!
            } else {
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
                } else if (targetBoundsPx != null && !isHold && !isCompletion) {
                    // Guidance v2: card on the opposite half of the screen from the target.
                    (targetBoundsPx.top + targetBoundsPx.bottom) / 2f < screenH / 2f
                } else {
                    true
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
                    CardPlacement.RectF(screenW / 2f, screenH * 0.25f, screenW / 2f + 1f, screenH * 0.25f + 1f)
                }

                val placement = CardPlacement.computeBannerPlacement(
                    screenWidth = screenW,
                    screenHeight = screenH,
                    targetInScreen = effectiveTarget,
                    bannerHeight = measuredBannerH,
                    insets = insets,
                    horizontalMarginPx = centeredMarginPx,
                    topGapPx = 10f * density,
                    bottomGapPx = 18f * density,
                    collisionPaddingPx = 44f * density,
                    keyboardVisible = keyboardVisible,
                    keyboardTopScreenY = keyboardTopPx ?: screenH,
                    preferBottom = preferBottom,
                )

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
                            duration = 150L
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

                finalBannerRect = CardPlacement.RectF(
                    placement.cardRect.left,
                    placement.cardRect.top,
                    placement.cardRect.right,
                    placement.cardRect.top + measuredBannerH,
                )
                activePosition = placement.position
                lastBannerKey = candidateKey
                lastBannerRect = finalBannerRect
            }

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
                val homeX = (finalBannerRect.left + finalBannerRect.right) / 2f
                val homeY = if (activePosition == CardPlacement.Position.BOTTOM) {
                    finalBannerRect.top
                } else {
                    finalBannerRect.bottom
                }
                hv.setHome(homeX, homeY)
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
                    softRing = softRing,
                )
            } else {
                removeHighlightNow()
            }
        }
    }

    fun showSuccessTick(onComplete: (() -> Unit)? = null) {
        if (!canDrawOverlays()) {
            onComplete?.invoke()
            return
        }
        runOnMainImmediate {
            highlightView?.showTickMode()
            if (onComplete != null) {
                mainHandler.postDelayed(onComplete, 130L)
            }
        }
    }

    fun hideHighlight() {
        runOnMainImmediate { removeHighlightNow() }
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
        runOnMainImmediate { removeStepCardNow() }
    }

    private fun removeStepCardNow() {
        bannerAnimator?.cancel()
        bannerAnimator = null
        lastBannerPosition = null
        lastBannerKey = null
        lastBannerRect = null
        userManualFlip = null
        lastFlipStepIndex = -1
        stepCardView?.let { v ->
            runCatching { windowManager.removeView(v) }
            stepCardView = null
            stepCardParams = null
        }
    }

    fun stopGuidanceAndRestoreBubble(onBubbleTap: () -> Unit) {
        runOnMainImmediate {
            removeHighlightNow()
            removeStepCardNow()
            showFloatingBubble(onTap = onBubbleTap, state = MicBubbleView.BubbleState.IDLE)
        }
    }

    fun showCircleSelection(
        hintText: String,
        onSelectionComplete: (List<SelectionPoint>, SelectionShape) -> Unit,
        onCancel: () -> Unit,
    ) {
        if (!canDrawOverlays()) {
            onCancel()
            return
        }
        mainHandler.post {
            removeCircleSelectionNow()
            removeHighlightNow()
            val view = CircleSelectionView(
                context = context,
                onSelectionComplete = { pts, shape ->
                    removeCircleSelectionNow()
                    onSelectionComplete(pts, shape)
                },
                onCancel = {
                    removeCircleSelectionNow()
                    onCancel()
                },
            ).apply {
                setHint(hintText)
            }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                overlayWindowType(),
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
            }
            runCatching {
                windowManager.addView(view, params)
                circleSelectionView = view
                view.requestFocus()
            }.onFailure {
                onCancel()
            }
        }
    }

    fun hideCircleSelection() {
        mainHandler.post { removeCircleSelectionNow() }
    }

    private fun removeCircleSelectionNow() {
        circleSelectionView?.let { v ->
            runCatching { windowManager.removeView(v) }
            circleSelectionView = null
        }
    }

    /** Replays the cursor flight and strong ring pulse to the current target ("Show me again"). */
    fun replayTargetHighlight() {
        runOnMainImmediate {
            highlightView?.replayFlight(!areAnimationsRemoved())
        }
    }

    fun hideAll() {
        runOnMainImmediate {
            removeCircleSelectionNow()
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
        /** Low-confidence target: softer ring (Guidance v2); a spoken position cue accompanies it. */
        private var softRing: Boolean = false
        private var animationsEnabled: Boolean = true
        private var strongPulse: Boolean = false
        private var showTick: Boolean = false
        private var keyboardVisible: Boolean = false
        private var keyboardTopScreenY: Float = screenHeight

        private val density = context.resources.displayMetrics.density
        private val locationBuf = IntArray(2)
        private val isDebuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        private var lastCalibLogKey: String? = null
        private val debugCalibPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.CYAN
            strokeWidth = 1.5f * density
        }

        private var pulseScale: Float = 1f
        private var bounceFraction: Float = 0f
        private var ringReveal: Float = 1f
        private var pulseAnimator: ValueAnimator? = null
        private var bounceAnimator: ValueAnimator? = null
        private var flightAnimator: ValueAnimator? = null
        private var activeStrongPulse: Boolean = false
        private var lastTargetForFlight: CardPlacement.RectF? = null
        private var pendingLayoutRecheck: Boolean = false

        private val cursor = PointF()
        private val flightStart = PointF()
        private val flightControl = PointF()
        private val flightEnd = PointF()
        private val home = PointF()
        private var hasHome = false
        private var cursorVisible = false
        private val trail = ArrayDeque<PointF>()
        private val flightInterpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)

        private val cursorCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
        }
        private val cursorHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = SaarthiOverlayTheme.CURSOR_HALO
        }
        private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = SaarthiOverlayTheme.CURSOR_TRAIL
        }
        private val tetherPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = SaarthiOverlayTheme.TETHER_LINE
            strokeWidth = 1.6f * density
        }

        private val scrimPaint = Paint().apply {
            style = Paint.Style.FILL
            color = Color.argb(24, 43, 27, 16)
        }
        private val glowOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = SaarthiOverlayTheme.GLOW_AMBER_OUTER
            strokeWidth = 12f * density
            strokeJoin = Paint.Join.ROUND
        }
        private val glowMidPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = SaarthiOverlayTheme.GLOW_AMBER_MID
            strokeWidth = 6.5f * density
            strokeJoin = Paint.Join.ROUND
        }
        private val boxFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = SaarthiOverlayTheme.HIGHLIGHT_FILL
        }
        private val contrastStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = SaarthiOverlayTheme.HIGHLIGHT_CONTRAST_OUTLINE
            strokeWidth = 5.4f * density
            strokeJoin = Paint.Join.ROUND
        }
        private val goldStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = SaarthiOverlayTheme.HIGHLIGHT_GOLD
            strokeWidth = 3.2f * density
            strokeJoin = Paint.Join.ROUND
        }
        private val tickCirclePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = SaarthiOverlayTheme.STATUS_SUCCESS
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
            color = SaarthiOverlayTheme.INK_DARK
            strokeWidth = 4.5f * density
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        private val arrowFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = SaarthiOverlayTheme.HIGHLIGHT_GOLD
        }

        fun setHome(screenX: Float, screenY: Float) {
            getLocationOnScreen(locationBuf)
            home.set(screenX - locationBuf[0], screenY - locationBuf[1])
            if (!hasHome) {
                cursor.set(home)
                hasHome = true
            }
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
            softRing: Boolean = false,
        ) {
            this.softRing = softRing
            val prevTarget = lastTargetForFlight
            val nextTarget = screenTarget?.let { CardPlacement.RectF(it.left, it.top, it.right, it.bottom) }
            val sameTarget = isSameTargetRect(prevTarget, nextTarget)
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
            if (!sameTarget && nextTarget != null && !showTick) {
                lastTargetForFlight = nextTarget
                startCursorFlight(nextTarget, animationsEnabled)
            } else if (nextTarget == null) {
                lastTargetForFlight = null
                cursorVisible = false
                trail.clear()
                ringReveal = 1f
            }
            ensureAnimators()
            invalidate()
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            super.onLayout(changed, left, top, right, bottom)
            if (pendingLayoutRecheck && width > 0 && height > 0) {
                pendingLayoutRecheck = false
                lastTargetForFlight?.let { target ->
                    startCursorFlight(target, animationsEnabled)
                }
            }
        }

        private fun startCursorFlight(targetInScreen: CardPlacement.RectF, animationsEnabled: Boolean) {
            if (width == 0 || height == 0) {
                pendingLayoutRecheck = true
            }
            getLocationOnScreen(locationBuf)
            val ox = locationBuf[0].toFloat()
            val oy = locationBuf[1].toFloat()
            val localLeft = targetInScreen.left - ox
            val localRight = targetInScreen.right - ox
            val localTop = targetInScreen.top - oy
            val localBottom = targetInScreen.bottom - oy
            val effectiveH = if (height > 0) height.toFloat() else screenHeight
            val edgeGuard = 14f * density
            val targetW = (localRight - localLeft).coerceAtLeast(1f)
            val destX = if (targetW >= 72f * density) {
                (localLeft + 10f * density).coerceIn(edgeGuard, (localRight - edgeGuard).coerceAtLeast(edgeGuard))
            } else {
                (localLeft - 4f * density).coerceAtLeast(edgeGuard)
            }
            val destY = ((localTop + localBottom) / 2f).coerceIn(edgeGuard, (effectiveH - edgeGuard).coerceAtLeast(edgeGuard))
            flightEnd.set(destX, destY)
            flightStart.set(if (cursorVisible) cursor else if (hasHome) home else flightEnd)
            flightControl.set(
                (flightStart.x + flightEnd.x) / 2f,
                (flightStart.y + flightEnd.y) / 2f - 48f * density,
            )
            cursorVisible = true
            trail.clear()
            flightAnimator?.cancel()
            if (!animationsEnabled) {
                cursor.set(flightEnd)
                ringReveal = 1f
                return
            }
            ringReveal = 0f
            flightAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 210L
                interpolator = flightInterpolator
                addUpdateListener { a ->
                    val f = a.animatedValue as Float
                    val u = 1f - f
                    cursor.set(
                        u * u * flightStart.x + 2f * u * f * flightControl.x + f * f * flightEnd.x,
                        u * u * flightStart.y + 2f * u * f * flightControl.y + f * f * flightEnd.y,
                    )
                    trail.addLast(PointF(cursor.x, cursor.y))
                    while (trail.size > 10) trail.removeFirst()
                    ringReveal = f.coerceIn(0f, 1f)
                    invalidate()
                }
                start()
            }
        }

        fun replayFlight(animEnabled: Boolean) {
            val target = lastTargetForFlight ?: screenTarget?.let { CardPlacement.RectF(it.left, it.top, it.right, it.bottom) } ?: return
            animationsEnabled = animEnabled
            strongPulse = true
            cursorVisible = false
            startCursorFlight(target, animEnabled)
            ensureAnimators()
            invalidate()
        }

        fun showTickMode() {
            showTick = true
            ringReveal = 1f
            flightAnimator?.cancel()
            pulseAnimator?.cancel()
            bounceAnimator?.cancel()
            pulseScale = 1f
            bounceFraction = 0f
            invalidate()
        }

        fun cancelAnimations() {
            flightAnimator?.cancel()
            flightAnimator = null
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
                val maxScale = if (strongPulse) 1.09f else 1.04f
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
            if (isDebuggable && debugCalibrationEnabled) {
                canvas.drawRect(mapped.left, mapped.top, mapped.right, mapped.bottom, debugCalibPaint)
                val calibKey = "${originX.toInt()},${originY.toInt()}|${rawTarget.toShortString()}"
                if (calibKey != lastCalibLogKey) {
                    lastCalibLogKey = calibKey
                    Log.d(
                        "SaarthiOverlayCalib",
                        "offset=($originX,$originY) screen=${rawTarget.toShortString()} overlay=(${mapped.left},${mapped.top},${mapped.right},${mapped.bottom})",
                    )
                }
            }

            val pad = 6f * density
            val (boxW, boxH) = computeSpotlightBoxSize(
                mapped.right - mapped.left + pad * 2f,
                mapped.bottom - mapped.top + pad * 2f,
                density,
            )
            val cx = (mapped.left + mapped.right) / 2f
            val cy = (mapped.top + mapped.bottom) / 2f

            val baseBox = RectF(cx - boxW / 2f, cy - boxH / 2f, cx + boxW / 2f, cy + boxH / 2f)
            val bloomScale = 0.88f + 0.12f * ringReveal
            val pulsedHalfW = (baseBox.width() * pulseScale * bloomScale) / 2f
            val pulsedHalfH = (baseBox.height() * pulseScale * bloomScale) / 2f
            val edgeMargin = 5f * density
            val viewW = if (width > 0) width.toFloat() else screenWidth
            val viewH = if (height > 0) height.toFloat() else screenHeight
            val pulsedBox = RectF(
                (cx - pulsedHalfW).coerceAtLeast(edgeMargin),
                (cy - pulsedHalfH).coerceAtLeast(edgeMargin),
                (cx + pulsedHalfW).coerceAtMost((viewW - edgeMargin).coerceAtLeast(edgeMargin + 1f)),
                (cy + pulsedHalfH).coerceAtMost((viewH - edgeMargin).coerceAtLeast(edgeMargin + 1f)),
            )
            val radius = 14f * density

            // 1. Warm gold highlight fill + dual-contrast espresso/amber glowing border
            val confidenceAlpha = if (softRing) ai.saarthi.resolve.GuidanceConfig.LOW_CONFIDENCE_RING_ALPHA else 1f
            val alphaScale = ((0.72f + 0.28f * ringReveal) * confidenceAlpha).coerceIn(0f, 1f)
            boxFillPaint.alpha = (24 * alphaScale).toInt()
            canvas.drawRoundRect(pulsedBox, radius, radius, boxFillPaint)

            glowOuterPaint.alpha = (68 * alphaScale).toInt()
            canvas.drawRoundRect(pulsedBox, radius, radius, glowOuterPaint)

            glowMidPaint.alpha = (120 * alphaScale).toInt()
            canvas.drawRoundRect(pulsedBox, radius, radius, glowMidPaint)

            contrastStrokePaint.alpha = (204 * alphaScale).toInt()
            canvas.drawRoundRect(pulsedBox, radius, radius, contrastStrokePaint)

            goldStrokePaint.color = if (showTick) SaarthiOverlayTheme.STATUS_SUCCESS else SaarthiOverlayTheme.HIGHLIGHT_GOLD
            goldStrokePaint.alpha = (255 * alphaScale).toInt()
            canvas.drawRoundRect(pulsedBox, radius, radius, goldStrokePaint)

            if (showTick) {
                drawCenterTick(canvas, cx, cy)
                return
            }

            // 2. Smooth tether line from floating guide bar + flying Bezier cursor + ring dot
            if (cursorVisible) {
                if (hasHome) {
                    canvas.drawLine(home.x, home.y, cursor.x, cursor.y, tetherPaint)
                }
                val trailSize = trail.size
                trail.forEachIndexed { i, pt ->
                    val frac = (i + 1).toFloat() / maxOf(1, trailSize)
                    trailPaint.alpha = (120 * frac).toInt()
                    canvas.drawCircle(pt.x, pt.y, (2.5f + 3.5f * frac) * density, trailPaint)
                }
                canvas.drawCircle(cursor.x, cursor.y, 10f * density, cursorHaloPaint)
                canvas.drawCircle(cursor.x, cursor.y, 4.5f * density, cursorCorePaint)
            }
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
            if (offScreenDirection == OffScreenDirection.SWIPE_BACK) {
                drawSwipeBackHint(canvas, safe, sizePx)
                return
            }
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

        /** Gesture navigation has no Back button: animate an arrow sliding in from the left edge. */
        private fun drawSwipeBackHint(canvas: Canvas, safe: CardPlacement.RectF, sizePx: Float) {
            val travel = 36f * density
            val cy = (safe.top + safe.bottom) / 2f
            val tailX = safe.left + 6f * density + bounceFraction * travel
            val tipX = tailX + sizePx * 1.4f
            val half = sizePx * 0.42f
            val shaft = sizePx * 0.16f
            val neckX = tipX - sizePx * 0.5f
            val path = Path().apply {
                moveTo(tipX, cy)
                lineTo(neckX, cy - half)
                lineTo(neckX, cy - shaft)
                lineTo(tailX, cy - shaft)
                lineTo(tailX, cy + shaft)
                lineTo(neckX, cy + shaft)
                lineTo(neckX, cy + half)
                close()
            }
            canvas.drawRect(safe.left, cy - sizePx * 1.6f, safe.left + 4f * density, cy + sizePx * 1.6f, arrowFillPaint)
            canvas.drawPath(path, arrowOutlinePaint)
            canvas.drawPath(path, arrowFillPaint)
        }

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
