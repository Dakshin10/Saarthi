package ai.saarthi.screen

import ai.saarthi.net.model.WindowKind
import ai.saarthi.resolve.GuidanceConfig
import ai.saarthi.screen.SnapshotBuilder.PxRect
import ai.saarthi.screen.SnapshotBuilder.RawTreeNode
import ai.saarthi.screen.SnapshotBuilder.RawWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SnapshotBuilderTest {

    private val w = 1080
    private val h = 2400
    private val appWin = RawWindow(0, SnapshotBuilder.WINDOW_TYPE_APPLICATION, "com.whatsapp", 1, PxRect(0, 0, w, h))

    @Test
    fun `toolbar title survives the 600 node cap even when it is last in tree order`() {
        val nodes = ArrayList<RawTreeNode>()
        nodes.add(RawTreeNode(-1, 0, "android.widget.FrameLayout", null, null, null, PxRect(0, 0, w, h)))
        repeat(GuidanceConfig.MAX_SCAN_NODES + 200) { i ->
            nodes.add(RawTreeNode(0, 0, "android.widget.TextView", "com.whatsapp:id/row", "Row $i", null, PxRect(0, 500, w, 560), clickable = true))
        }
        val toolbarIdx = nodes.size
        nodes.add(RawTreeNode(0, 0, "androidx.appcompat.widget.Toolbar", "com.whatsapp:id/toolbar", null, null, PxRect(0, 60, w, 220)))
        nodes.add(RawTreeNode(toolbarIdx, 0, "android.widget.TextView", null, "Settings", null, PxRect(150, 90, 700, 190)))

        val snap = SnapshotBuilder.build(1, listOf(appWin), nodes, w, h)
        assertTrue(snap.nodes.size <= GuidanceConfig.MAX_SCAN_NODES)
        assertEquals(listOf("Settings"), snap.titleTexts)
    }

    @Test
    fun `clickable ancestor larger than 60 percent of screen is not promoted`() {
        val nodes = listOf(
            RawTreeNode(-1, 0, "android.widget.FrameLayout", null, null, null, PxRect(0, 0, w, h), clickable = true),
            RawTreeNode(0, 0, "android.widget.LinearLayout", null, null, null, PxRect(0, 500, w, 640), clickable = true),
            RawTreeNode(1, 0, "android.widget.TextView", null, "Font size", null, PxRect(40, 520, 600, 600)),
            RawTreeNode(0, 0, "android.widget.TextView", null, "Loose label", null, PxRect(40, 900, 600, 980)),
        )
        val snap = SnapshotBuilder.build(1, listOf(appWin), nodes, w, h)
        val inRow = snap.nodes.first { it.text == "Font size" }
        val loose = snap.nodes.first { it.text == "Loose label" }
        val row = snap.nodes.first { it.className == "android.widget.LinearLayout" }
        assertEquals(row.id, inRow.clickableAncestorId)
        assertNull(loose.clickableAncestorId)
    }

    @Test
    fun `window kinds are classified from bounds and structure`() {
        val dialog = RawWindow(1, SnapshotBuilder.WINDOW_TYPE_APPLICATION, "com.whatsapp", 2, PxRect(100, 800, 980, 1600))
        val popup = RawWindow(2, SnapshotBuilder.WINDOW_TYPE_APPLICATION, "com.whatsapp", 3, PxRect(500, 80, 1060, 900))
        val sheet = RawWindow(3, SnapshotBuilder.WINDOW_TYPE_APPLICATION, "com.whatsapp", 4, PxRect(0, 1400, w, h))
        val nav = RawWindow(4, SnapshotBuilder.WINDOW_TYPE_SYSTEM, "com.android.systemui", 5, PxRect(0, 2280, w, h))
        val wf = w.toFloat()
        val hf = h.toFloat()
        assertEquals(WindowKind.APPLICATION, SnapshotBuilder.classifyWindow(appWin, emptyList(), wf, hf, true))
        assertEquals(WindowKind.DIALOG, SnapshotBuilder.classifyWindow(dialog, emptyList(), wf, hf, false))
        assertEquals(WindowKind.POPUP_MENU, SnapshotBuilder.classifyWindow(popup, emptyList(), wf, hf, false))
        assertEquals(WindowKind.BOTTOM_SHEET, SnapshotBuilder.classifyWindow(sheet, emptyList(), wf, hf, false))
        assertEquals(WindowKind.SYSTEM, SnapshotBuilder.classifyWindow(nav, emptyList(), wf, hf, false))
        val fullscreenSheet = RawWindow(5, SnapshotBuilder.WINDOW_TYPE_APPLICATION, "com.whatsapp", 6, PxRect(0, 0, w, h))
        val sheetNodes = listOf(RawTreeNode(-1, 5, "android.widget.FrameLayout", "com.whatsapp:id/design_bottom_sheet", null, null, PxRect(0, 1400, w, h)))
        assertEquals(WindowKind.BOTTOM_SHEET, SnapshotBuilder.classifyWindow(fullscreenSheet, sheetNodes, wf, hf, false))
    }

    @Test
    fun `progress bar marks the snapshot as loading and own overlay windows are ignored`() {
        val own = RawWindow(1, SnapshotBuilder.WINDOW_TYPE_ACCESSIBILITY_OVERLAY, "ai.saarthi", 9, PxRect(0, 0, w, h))
        val nodes = listOf(
            RawTreeNode(-1, 0, "android.widget.ProgressBar", null, null, null, PxRect(500, 1100, 580, 1180)),
            RawTreeNode(-1, 1, "android.widget.TextView", null, "Saarthi card", null, PxRect(0, 2000, w, 2300)),
        )
        val snap = SnapshotBuilder.build(1, listOf(appWin, own), nodes, w, h)
        assertTrue(snap.isLoading)
        assertTrue(snap.nodes.none { it.text == "Saarthi card" })
        assertEquals("com.whatsapp", snap.packageName)
    }

    @Test
    fun `fullscreen loading_layout FrameLayout container does not mark loaded app as loading`() {
        val ytWin = RawWindow(0, SnapshotBuilder.WINDOW_TYPE_APPLICATION, "com.google.android.youtube", 1, PxRect(0, 0, w, h))
        val nodes = listOf(
            RawTreeNode(-1, 0, "android.widget.FrameLayout", "com.google.android.youtube:id/loading_layout", null, null, PxRect(0, 218, w, h)),
            RawTreeNode(0, 0, "android.widget.Button", "com.google.android.youtube:id/settings", "Settings", "Settings", PxRect(900, 100, 1040, 200), clickable = true),
        )
        val snap = SnapshotBuilder.build(1, listOf(ytWin), nodes, w, h)
        org.junit.Assert.assertFalse("Container FrameLayout loading_layout must not stall SettleDetector", snap.isLoading)
    }
}
