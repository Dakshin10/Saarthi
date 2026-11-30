package ai.saarthi.resolve

import ai.saarthi.resolve.ClickAttributor.Attribution
import ai.saarthi.resolve.ClickAttributor.ClickSource
import ai.saarthi.resolve.ClickAttributor.TargetRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TapAdvanceTest {

    @Test
    fun `label variants strip verbs, alternatives and live-state suffix`() {
        val v = LabelVariants.expand(listOf("Tap Voice call / Audio call", "Calls, ongoing call"))
        assertTrue(v.containsAll(listOf("Voice call", "Audio call", "Calls")))
        assertEquals("Tap Voice call / Audio call", v.first())
    }

    @Test
    fun `tap on control with step label counts even when highlight is elsewhere`() {
        val src = ClickSource("com.whatsapp:id/voice", listOf("Voice call"), listOf(0.8f, 0.02f, 0.9f, 0.08f), true)
        val target = TargetRef(null, emptyList(), listOf(0.1f, 0.5f, 0.2f, 0.6f), labels = listOf("Voice call"))
        assertEquals(Attribution.TapTarget, ClickAttributor.attribute(src, target))
    }

    @Test
    fun `tap on control with step label counts when nothing is highlighted`() {
        val src = ClickSource(null, listOf("Calls, ongoing call"), listOf(0.75f, 0.9f, 1f, 0.98f), true)
        val target = TargetRef(null, emptyList(), null, labels = listOf("Calls"))
        assertEquals(Attribution.TapTarget, ClickAttributor.attribute(src, target))
    }

    @Test
    fun `pick-a-person step accepts any full-width list row`() {
        val row = ClickSource("com.whatsapp:id/contact_row_container", listOf("Someone"), listOf(0f, 0.4f, 1f, 0.48f), true)
        val target = TargetRef(null, emptyList(), null, anyListRow = true)
        assertEquals(Attribution.TapTarget, ClickAttributor.attribute(row, target))
    }

    @Test
    fun `wrong control is still reported as other`() {
        val src = ClickSource(null, listOf("Camera"), listOf(0.6f, 0.02f, 0.7f, 0.08f), true)
        val target = TargetRef(null, emptyList(), listOf(0.8f, 0.02f, 0.9f, 0.08f), labels = listOf("Voice call"))
        assertTrue(ClickAttributor.attribute(src, target) is Attribution.TapOther)
    }
}
