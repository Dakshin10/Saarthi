package ai.saarthi.overlay

/**
 * StepCard placement algorithm (P9, 03 §5.2, D2).
 * Places the card so it never intersects targetRect + 24 dp padding,
 * avoids the IME keyboard, and prefers the opposite half of the screen.
 */
object CardPlacement {
    data class RectF(val left: Float, val top: Float, val right: Float, val bottom: Float)

    data class Insets(
        val statusBarTop: Float = 0f,
        val cutoutTop: Float = 0f,
        val cutoutLeft: Float = 0f,
        val cutoutRight: Float = 0f,
        val gestureBottom: Float = 0f,
    )

    enum class Position { TOP, BOTTOM, PILL_TOP }

    data class Placement(val position: Position, val cardRect: RectF)

    enum class ArrowSide { BELOW, ABOVE, LEFT, RIGHT }

    data class ArrowPlacement(
        val side: ArrowSide,
        val bounds: RectF,
        val tipX: Float,
        val tipY: Float,
        val freeSpace: Float,
    )

    fun mapScreenRectToOverlay(
        screenRect: RectF,
        overlayOriginX: Float,
        overlayOriginY: Float,
    ): RectF = RectF(
        left = screenRect.left - overlayOriginX,
        top = screenRect.top - overlayOriginY,
        right = screenRect.right - overlayOriginX,
        bottom = screenRect.bottom - overlayOriginY,
    )

    fun computeSafeBounds(
        screenWidth: Float,
        screenHeight: Float,
        overlayOriginX: Float,
        overlayOriginY: Float,
        insets: Insets,
        keyboardVisible: Boolean = false,
        keyboardTopScreenY: Float = screenHeight,
    ): RectF {
        val safeScreenLeft = maxOf(0f, insets.cutoutLeft)
        val safeScreenTop = maxOf(insets.statusBarTop, insets.cutoutTop)
        val safeScreenRight = screenWidth - maxOf(0f, insets.cutoutRight)
        val safeScreenBottom = if (keyboardVisible) {
            minOf(screenHeight - maxOf(0f, insets.gestureBottom), keyboardTopScreenY)
        } else {
            screenHeight - maxOf(0f, insets.gestureBottom)
        }
        return RectF(
            left = maxOf(0f, safeScreenLeft - overlayOriginX),
            top = maxOf(0f, safeScreenTop - overlayOriginY),
            right = maxOf(0f, safeScreenRight - overlayOriginX),
            bottom = maxOf(0f, safeScreenBottom - overlayOriginY),
        )
    }

    fun inferTopRegionTarget(targetRegionHint: String?, captionText: String): Boolean {
        val hint = targetRegionHint?.trim()?.lowercase().orEmpty()
        if (hint.startsWith("top")) return true
        if (hint.isNotEmpty()) return false
        val low = captionText.lowercase()
        return low.contains("top right") ||
            low.contains("top left") ||
            low.contains("top-right") ||
            low.contains("three dots") ||
            low.contains("more options") ||
            low.contains("மேல்") ||
            low.contains("ऊपर")
    }

    fun computeBannerPlacement(
        screenWidth: Float,
        screenHeight: Float,
        targetInScreen: RectF,
        bannerHeight: Float,
        insets: Insets = Insets(),
        horizontalMarginPx: Float = 24f,
        topGapPx: Float = 8f,
        bottomGapPx: Float = 12f,
        collisionPaddingPx: Float = 16f,
        keyboardVisible: Boolean = false,
        keyboardTopScreenY: Float = screenHeight,
        preferBottom: Boolean = true,
        bottomReservedPx: Float = 0f,
    ): Placement {
        val left = maxOf(0f, insets.cutoutLeft) + horizontalMarginPx
        val right = maxOf(left + 120f, screenWidth - maxOf(0f, insets.cutoutRight) - horizontalMarginPx)
        val topBase = maxOf(insets.statusBarTop, insets.cutoutTop) + topGapPx
        val baseBottom = if (keyboardVisible) {
            minOf(screenHeight - maxOf(0f, insets.gestureBottom), keyboardTopScreenY)
        } else {
            screenHeight - maxOf(0f, insets.gestureBottom)
        }
        // Keep the host app's bottom navigation bar (tabs) visible and tappable.
        val usableBottom = if (!keyboardVisible && bottomReservedPx > 0f) {
            maxOf(topBase + bannerHeight, minOf(baseBottom, screenHeight - bottomReservedPx))
        } else {
            baseBottom
        }
        val bottomBase = maxOf(topBase, usableBottom - bottomGapPx - bannerHeight)

        val topCandidate = RectF(left, topBase, right, topBase + bannerHeight)
        val bottomCandidate = RectF(left, bottomBase, right, bottomBase + bannerHeight)
        val paddedTarget = RectF(
            targetInScreen.left - collisionPaddingPx,
            targetInScreen.top - collisionPaddingPx,
            targetInScreen.right + collisionPaddingPx,
            targetInScreen.bottom + collisionPaddingPx,
        )

        if (preferBottom) {
            if (!intersects(bottomCandidate, paddedTarget)) {
                return Placement(Position.BOTTOM, bottomCandidate)
            }
            if (!intersects(topCandidate, paddedTarget)) {
                return Placement(Position.TOP, topCandidate)
            }
        } else {
            if (!intersects(topCandidate, paddedTarget)) {
                return Placement(Position.TOP, topCandidate)
            }
            if (!intersects(bottomCandidate, paddedTarget)) {
                return Placement(Position.BOTTOM, bottomCandidate)
            }
        }
        val targetCenterY = (targetInScreen.top + targetInScreen.bottom) / 2f
        return if (targetCenterY < usableBottom / 2f) {
            Placement(Position.BOTTOM, bottomCandidate)
        } else {
            Placement(Position.TOP, topCandidate)
        }
    }

    fun chooseArrowSide(
        safeBounds: RectF,
        targetBox: RectF,
        bannerRect: RectF? = null,
        arrowSizePx: Float,
        gapPx: Float,
        bounceHeadroomPx: Float = 0f,
    ): ArrowPlacement {
        val effectiveGap = gapPx + bounceHeadroomPx
        val halfArrow = arrowSizePx / 2f
        val targetCenterX = (targetBox.left + targetBox.right) / 2f
        val targetCenterY = (targetBox.top + targetBox.bottom) / 2f

        val minCx = minOf(safeBounds.right - halfArrow, safeBounds.left + halfArrow)
        val maxCx = maxOf(safeBounds.left + halfArrow, safeBounds.right - halfArrow)
        val cx = targetCenterX.coerceIn(minCx, maxCx)

        val minCy = minOf(safeBounds.bottom - halfArrow, safeBounds.top + halfArrow)
        val maxCy = maxOf(safeBounds.top + halfArrow, safeBounds.bottom - halfArrow)
        val cy = targetCenterY.coerceIn(minCy, maxCy)

        data class Candidate(val side: ArrowSide, val bounds: RectF, val tipX: Float, val tipY: Float, val freeSpace: Float)

        val belowBannerLimit = if (bannerRect != null && bannerRect.top >= targetBox.bottom &&
            bannerRect.left < cx + halfArrow && bannerRect.right > cx - halfArrow
        ) {
            minOf(safeBounds.bottom, bannerRect.top)
        } else {
            safeBounds.bottom
        }
        val belowFree = belowBannerLimit - (targetBox.bottom + effectiveGap)

        val aboveBannerLimit = if (bannerRect != null && bannerRect.bottom <= targetBox.top &&
            bannerRect.left < cx + halfArrow && bannerRect.right > cx - halfArrow
        ) {
            maxOf(safeBounds.top, bannerRect.bottom)
        } else {
            safeBounds.top
        }
        val aboveFree = (targetBox.top - effectiveGap) - aboveBannerLimit

        val rightFree = safeBounds.right - (targetBox.right + effectiveGap)
        val leftFree = (targetBox.left - effectiveGap) - safeBounds.left

        val candidates = listOf(
            Candidate(
                ArrowSide.BELOW,
                RectF(cx - halfArrow, targetBox.bottom + effectiveGap, cx + halfArrow, targetBox.bottom + effectiveGap + arrowSizePx),
                cx,
                targetBox.bottom + gapPx,
                belowFree,
            ),
            Candidate(
                ArrowSide.ABOVE,
                RectF(cx - halfArrow, targetBox.top - effectiveGap - arrowSizePx, cx + halfArrow, targetBox.top - effectiveGap),
                cx,
                targetBox.top - gapPx,
                aboveFree,
            ),
            Candidate(
                ArrowSide.LEFT,
                RectF(targetBox.left - effectiveGap - arrowSizePx, cy - halfArrow, targetBox.left - effectiveGap, cy + halfArrow),
                targetBox.left - gapPx,
                cy,
                leftFree,
            ),
            Candidate(
                ArrowSide.RIGHT,
                RectF(targetBox.right + effectiveGap, cy - halfArrow, targetBox.right + effectiveGap + arrowSizePx, cy + halfArrow),
                targetBox.right + gapPx,
                cy,
                rightFree,
            ),
        )

        fun isValid(c: Candidate): Boolean {
            val b = c.bounds
            val insideSafe = b.left >= safeBounds.left - 0.5f &&
                b.top >= safeBounds.top - 0.5f &&
                b.right <= safeBounds.right + 0.5f &&
                b.bottom <= safeBounds.bottom + 0.5f
            if (!insideSafe) return false
            if (intersects(b, targetBox)) return false
            if (bannerRect != null && intersects(b, bannerRect)) return false
            return true
        }

        val chosen = candidates.filter(::isValid).maxByOrNull { it.freeSpace }
            ?: candidates.maxByOrNull { it.freeSpace }!!

        // Clamp strictly within safeBounds as final safeguard
        val width = chosen.bounds.right - chosen.bounds.left
        val height = chosen.bounds.bottom - chosen.bounds.top
        val clampedLeft = chosen.bounds.left.coerceIn(safeBounds.left, maxOf(safeBounds.left, safeBounds.right - width))
        val clampedTop = chosen.bounds.top.coerceIn(safeBounds.top, maxOf(safeBounds.top, safeBounds.bottom - height))
        val clampedBounds = RectF(clampedLeft, clampedTop, clampedLeft + width, clampedTop + height)
        val clampedTipX = chosen.tipX.coerceIn(safeBounds.left, safeBounds.right)
        val clampedTipY = chosen.tipY.coerceIn(safeBounds.top, safeBounds.bottom)

        return ArrowPlacement(
            side = chosen.side,
            bounds = clampedBounds,
            tipX = clampedTipX,
            tipY = clampedTipY,
            freeSpace = chosen.freeSpace,
        )
    }

    fun compute(
        screenWidth: Float,
        screenHeight: Float,
        target: RectF,
        cardHeight: Float,
        paddingDp: Float = 24f,
        keyboardVisible: Boolean = false,
        keyboardTop: Float = screenHeight,
    ): Placement {
        val usableBottom = if (keyboardVisible) minOf(screenHeight, keyboardTop) else screenHeight
        val targetCenterY = (target.top + target.bottom) / 2f

        val topCandidate = RectF(0f, 0f, screenWidth, cardHeight)
        val bottomCandidate = RectF(0f, usableBottom - cardHeight, screenWidth, usableBottom)

        val paddedTarget = RectF(
            target.left - paddingDp,
            target.top - paddingDp,
            target.right + paddingDp,
            target.bottom + paddingDp,
        )

        val preferBottom = targetCenterY < usableBottom / 2f
        if (preferBottom && !intersects(bottomCandidate, paddedTarget)) {
            return Placement(Position.BOTTOM, bottomCandidate)
        }
        if (!intersects(topCandidate, paddedTarget)) {
            return Placement(Position.TOP, topCandidate)
        }
        if (!intersects(bottomCandidate, paddedTarget)) {
            return Placement(Position.BOTTOM, bottomCandidate)
        }
        // Tiny screen fallback -> compact pill at top
        return Placement(Position.PILL_TOP, RectF(0f, 0f, screenWidth, cardHeight * 0.5f))
    }

    private fun intersects(a: RectF, b: RectF): Boolean =
        a.left < b.right && a.right > b.left && a.top < b.bottom && a.bottom > b.top
}
