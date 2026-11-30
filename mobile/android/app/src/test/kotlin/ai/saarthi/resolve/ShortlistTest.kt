package ai.saarthi.resolve

import ai.saarthi.screen.RedactedElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortlistTest {

    private fun makeEl(
        index: Int,
        text: String? = null,
        desc: String? = null,
        viewId: String? = null,
        role: String = "text",
        region: String = "middle_center",
        clickable: Boolean = false,
        scrollable: Boolean = false,
    ): RedactedElement = RedactedElement(
        id = "e$index",
        text = text,
        contentDesc = desc,
        viewId = viewId,
        role = role,
        boundsNorm = listOf(0.1f, 0.2f, 0.9f, 0.3f),
        region = region,
        clickable = clickable,
        visible = true,
        scrollable = scrollable,
    )

    @Test
    fun shortlistCapsAt25AndAlwaysKeepsSearchTabsOverflowAndBack() {
        val list = mutableListOf<RedactedElement>()
        for (i in 0 until 40) {
            list.add(makeEl(i, text = "Item $i", clickable = i < 30))
        }
        // Append critical navigation controls late in the tree (after index 40)
        list.add(makeEl(40, desc = "Search", viewId = "app:id/action_search", role = "image_button", region = "top_right", clickable = true))
        list.add(makeEl(41, text = "Settings", viewId = "app:id/bottom_tab_settings", region = "bottom_center", clickable = true))
        list.add(makeEl(42, desc = "More options", viewId = "app:id/overflow_menu", region = "top_right", clickable = true))
        list.add(makeEl(43, desc = "Navigate up", viewId = "app:id/back_btn", region = "top_left", clickable = true))
        list.add(makeEl(44, role = "scroll_view", scrollable = true))

        val res = StepResolver.shortlistForLiveAgent(list, maxElements = 25)
        assertTrue(res.elements.size <= 25)
        assertTrue(res.canScrollDown)

        val keptIds = res.elements.map { it.id }.toSet()
        assertTrue("Search retained", "e40" in keptIds)
        assertTrue("Tab retained", "e41" in keptIds)
        assertTrue("Overflow retained", "e42" in keptIds)
        assertTrue("Back retained", "e43" in keptIds)
    }

    @Test
    fun nonScrollableScreenReportsCanScrollDownFalse() {
        val list = listOf(
            makeEl(0, text = "OK", clickable = true),
            makeEl(1, text = "Cancel", clickable = true),
        )
        val res = StepResolver.shortlistForLiveAgent(list, maxElements = 25)
        assertEquals(2, res.elements.size)
        assertFalse(res.canScrollDown)
    }
}
