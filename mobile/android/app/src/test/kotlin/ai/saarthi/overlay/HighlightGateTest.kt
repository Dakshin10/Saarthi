package ai.saarthi.overlay

import ai.saarthi.overlay.HighlightGate.Box
import ai.saarthi.resolve.StepResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HighlightGateTest {

    private val density = 3f
    private val visible = Box(0f, 0f, 1080f, 2200f)

    @Test
    fun `stale highlight is never drawn`() {
        assertTrue(HighlightGate.canDraw(7, 7))
        assertFalse(HighlightGate.canDraw(6, 7))
        assertFalse(HighlightGate.canDraw(null, 7))
        assertFalse(HighlightGate.canDraw(7, null))
    }

    @Test
    fun `small targets are padded to at least 48dp`() {
        val box = HighlightGate.ringBox(Box(500f, 500f, 530f, 520f), 0f, 0f, density, visible)!!
        assertEquals(144f, box.width, 0.01f)
        assertEquals(144f, box.height, 0.01f)
        assertEquals(515f, (box.left + box.right) / 2f, 0.01f)
    }

    @Test
    fun `screen bounds are mapped by subtracting the overlay origin (cutout or status bar offset)`() {
        val box = HighlightGate.ringBox(Box(100f, 400f, 400f, 600f), 0f, 96f, density, visible)!!
        assertEquals(304f, box.top, 0.01f)
        assertEquals(504f, box.bottom, 0.01f)
    }

    @Test
    fun `ring is clipped to the visible band and dropped when nothing is visible`() {
        val clipped = HighlightGate.ringBox(Box(0f, 2100f, 1080f, 2400f), 0f, 0f, density, visible)!!
        assertEquals(2200f, clipped.bottom, 0.01f)
        assertNull(HighlightGate.ringBox(Box(0f, 2300f, 1080f, 2400f), 0f, 0f, density, visible))
    }

    @Test
    fun `low confidence gets the soft ring and a localized position cue`() {
        assertEquals(HighlightGate.RingStyle.SOFT, HighlightGate.styleFor(StepResolver.Confidence.LOW))
        assertEquals(HighlightGate.RingStyle.SOLID, HighlightGate.styleFor(StepResolver.Confidence.HIGH))
        val b = listOf(0.85f, 0.03f, 0.97f, 0.09f)
        assertEquals("at the top right of the screen", HighlightGate.positionCue(b, "en"))
        assertTrue(HighlightGate.positionCue(b, "ta").contains("வலது"))
        assertTrue(HighlightGate.positionCue(b, "hi").contains("दाएँ"))
    }

    @Test
    fun `clipped targets are detected so a scroll hint is shown instead of a sliver`() {
        assertTrue(StepResolver.isClipped(listOf(0f, 0.9f, 1f, 1.0f), 0.08f, 0.93f))
        assertFalse(StepResolver.isClipped(listOf(0f, 0.5f, 1f, 0.56f), 0.08f, 0.93f))
    }

    @Test
    fun `card placement never overlaps target or IME keyboard`() {
        val targetBottomHalf = CardPlacement.RectF(120f, 1100f, 960f, 1240f)
        val keyboardTopY = 1400f
        val placement = CardPlacement.computeBannerPlacement(
            screenWidth = 1080f,
            screenHeight = 2400f,
            targetInScreen = targetBottomHalf,
            bannerHeight = 280f,
            insets = CardPlacement.Insets(statusBarTop = 80f, gestureBottom = 100f),
            collisionPaddingPx = 48f,
            keyboardVisible = true,
            keyboardTopScreenY = keyboardTopY,
            preferBottom = true,
        )
        assertEquals(CardPlacement.Position.TOP, placement.position)
        assertTrue(placement.cardRect.bottom <= keyboardTopY)
        val overlapsTarget = placement.cardRect.left < targetBottomHalf.right &&
            placement.cardRect.right > targetBottomHalf.left &&
            placement.cardRect.top < targetBottomHalf.bottom &&
            placement.cardRect.bottom > targetBottomHalf.top
        assertFalse(overlapsTarget)
    }

    @Test
    fun `bottom-first card stays at bottom when middle-lower target does not overlap`() {
        // Samsung One UI "Connections" row at y=0.556..0.583 on 1080x2340 should keep card at BOTTOM.
        val connectionsTarget = CardPlacement.RectF(26f, 1300f, 1054f, 1404f)
        val placement = CardPlacement.computeBannerPlacement(
            screenWidth = 1080f,
            screenHeight = 2340f,
            targetInScreen = connectionsTarget,
            bannerHeight = 280f,
            insets = CardPlacement.Insets(statusBarTop = 92f, gestureBottom = 80f),
            collisionPaddingPx = 44f * 2.625f,
            keyboardVisible = false,
        )
        assertEquals(CardPlacement.Position.BOTTOM, placement.position)
    }
}
