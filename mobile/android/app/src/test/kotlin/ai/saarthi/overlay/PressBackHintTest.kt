package ai.saarthi.overlay

import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PressBackHintTest {

    @Test
    fun `press-back hint exists in en ta hi for both visible-back and gesture cases`() {
        listOf("en", "ta", "hi").forEach { lang ->
            val visible = GuidedStrings.pressBackHint(lang, hasVisibleBack = true)
            val gesture = GuidedStrings.pressBackHint(lang, hasVisibleBack = false)
            assertTrue(lang, visible.isNotBlank() && gesture.isNotBlank())
            assertNotEquals(lang, visible, gesture)
        }
        assertNotEquals(
            GuidedStrings.pressBackHint("en", true),
            GuidedStrings.pressBackHint("ta", true),
        )
    }
}
