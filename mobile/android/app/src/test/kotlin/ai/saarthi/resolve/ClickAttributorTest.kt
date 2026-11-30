package ai.saarthi.resolve

import ai.saarthi.resolve.ClickAttributor.Attribution
import ai.saarthi.resolve.ClickAttributor.ClickSource
import ai.saarthi.resolve.ClickAttributor.TargetRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClickAttributorTest {

    private val target = TargetRef("com.whatsapp:id/title", listOf("Settings"), listOf(0.5f, 0.2f, 0.95f, 0.26f))

    @Test
    fun `same resource id and text is the target`() {
        val src = ClickSource("com.whatsapp:id/title", listOf("Settings"), null, clickable = true)
        assertEquals(Attribution.TapTarget, ClickAttributor.attribute(src, target))
    }

    @Test
    fun `recycled row with same id but different text is another control`() {
        val src = ClickSource("com.whatsapp:id/title", listOf("Linked devices"), listOf(0.5f, 0.3f, 0.95f, 0.36f), clickable = true)
        assertTrue(ClickAttributor.attribute(src, target) is Attribution.TapOther)
    }

    @Test
    fun `bounds IoU of at least 0_6 is the target`() {
        val src = ClickSource(null, emptyList(), listOf(0.52f, 0.2f, 0.95f, 0.26f), clickable = true)
        assertEquals(Attribution.TapTarget, ClickAttributor.attribute(src, target))
    }

    @Test
    fun `clickable row containing the target, or icon inside it, is the target`() {
        val row = ClickSource(null, emptyList(), listOf(0f, 0.18f, 1f, 0.28f), clickable = true)
        val icon = ClickSource(null, emptyList(), listOf(0.6f, 0.21f, 0.65f, 0.25f), clickable = true)
        assertEquals(Attribution.TapTarget, ClickAttributor.attribute(row, target))
        assertEquals(Attribution.TapTarget, ClickAttributor.attribute(icon, target))
    }

    @Test
    fun `full-screen clickable container is not treated as the target's ancestor`() {
        val screen = ClickSource(null, emptyList(), listOf(0f, 0f, 1f, 1f), clickable = true)
        assertTrue(ClickAttributor.attribute(screen, target) is Attribution.TapOther)
    }

    @Test
    fun `no resolved target and no label is no attribution`() {
        assertEquals(Attribution.None, ClickAttributor.attribute(ClickSource(null, emptyList(), null, clickable = false), null))
    }

    @Test
    fun `click records expire`() {
        val rec = ClickAttributor.ClickRecord(Attribution.TapTarget, atMs = 1_000, snapshotId = 1)
        assertTrue(rec.isFresh(1_000 + GuidanceConfig.CLICK_ATTRIBUTION_TTL_MS))
        assertFalse(rec.isFresh(1_001 + GuidanceConfig.CLICK_ATTRIBUTION_TTL_MS))
    }

    @Test
    fun `scroll tracker records direction`() {
        val s = ScrollTracker()
        s.onScrolled(deltaY = 120)
        assertEquals(ScrollTracker.Direction.DOWN, s.lastDirection)
        s.onScrolled(deltaY = 0, fromIndexDelta = -3)
        assertEquals(ScrollTracker.Direction.UP, s.lastDirection)
    }
}
