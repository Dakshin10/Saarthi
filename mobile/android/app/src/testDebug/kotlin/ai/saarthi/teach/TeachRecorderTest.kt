package ai.saarthi.teach

import ai.saarthi.screen.RedactedElement
import ai.saarthi.screen.RedactedSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TeachRecorderTest {

    private fun elem(
        id: String,
        text: String?,
        viewId: String? = null,
        role: String = "list_item",
        checked: Boolean? = null,
    ) = RedactedElement(
        id = id,
        text = text,
        contentDesc = null,
        viewId = viewId,
        role = role,
        boundsNorm = listOf(0.1f, 0.2f, 0.9f, 0.3f),
        region = "middle_center",
        clickable = true,
        visible = true,
        checked = checked,
    )

    private fun snap(
        sig: String,
        vararg elements: RedactedElement,
        isSensitive: Boolean = false,
        pkg: String = "com.android.settings",
    ) = RedactedSnapshot(
        snapshotId = sig,
        packageName = pkg,
        windowClass = "Settings",
        elements = elements.toList(),
        truncated = false,
        imeVisible = false,
        uiLocaleGuess = "en",
        signature = sig,
        isSensitive = isSensitive,
    )

    @Test
    fun `records tap sequence with redacted text and localeIndependent selector`() {
        val rec = TeachRecorder()
        rec.start(
            seedTaskId = "sys.font_size",
            packageName = "com.android.settings",
            oemFamily = "samsung",
            osSkin = "one_ui",
            osBuild = "UP1A.231005",
            uiLocale = "en-IN",
            appVersionCode = 1400L,
        )
        val s1 = snap("sig_root", elem("e0", "Display", viewId = "com.android.settings:id/display"))
        val s2 = snap("sig_display", elem("e1", "Font size and style", viewId = "com.android.settings:id/font"))

        assertTrue(rec.onUserTap(s1, s2, "e0", timestampMs = 100L))
        val payload = rec.finish()
        assertNotNull(payload)
        assertTrue(payload!!.completed)
        assertEquals(1, payload.steps.size)
        assertEquals("tap", payload.steps[0].stepType)
        assertTrue(payload.steps[0].localeIndependent)
        assertEquals("Font size and style", payload.steps[0].postconditionLabels.first())
    }

    @Test
    fun `user_types step stores zero typed text and redacts PII in labels`() {
        val rec = TeachRecorder()
        rec.start("wa.send_photo", "com.whatsapp", "pixel")
        val s1 = snap("s1", elem("e0", "Search +91 9876543210", role = "edit_text"))
        val s2 = snap("s2", elem("e1", "Results"))

        assertTrue(rec.onTextInputEvent(s1, s2, "e0"))
        val payload = rec.finish()!!
        assertEquals(1, payload.steps.size)
        assertEquals("user_types", payload.steps[0].stepType)
        assertNull(payload.steps[0].text)
    }

    @Test
    fun `sensitive screen aborts recording and clears steps`() {
        val rec = TeachRecorder()
        rec.start("sys.wifi", "com.android.settings", "xiaomi")
        val s1 = snap("s1", elem("e0", "Wi-Fi"))
        val s2 = snap("s2", elem("e1", "Enter password for UPI PIN"), isSensitive = true)

        assertFalse(rec.onUserTap(s1, s2, "e0"))
        assertEquals("sensitive_screen", rec.abortedReason)
        assertFalse(rec.isRecording)
        val payload = rec.finish()!!
        assertFalse(payload.completed)
        assertEquals("sensitive_screen", payload.abortedReason)
        assertTrue(payload.steps.isEmpty())
    }
}
