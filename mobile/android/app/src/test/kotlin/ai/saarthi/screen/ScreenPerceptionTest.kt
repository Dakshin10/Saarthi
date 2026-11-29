package ai.saarthi.screen

import ai.saarthi.accessibility.EventDebouncer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenPerceptionTest {

    @Test
    fun redactor_masks_pii_and_preserves_times_dates_prices_versions() {
        assertEquals("Call [phone]", Redactor.redactText("Call 9876543210"))
        assertEquals("UPI [upi]", Redactor.redactText("UPI ramesh@okicici"))
        assertEquals("Mail [email]", Redactor.redactText("Mail user@example.com"))
        assertEquals("Card [card]", Redactor.redactText("Card 4111-2222-3333-4444"))
        assertEquals("IFSC [account]", Redactor.redactText("IFSC SBIN0001234"))
        assertTrue(Redactor.isSensitiveOtpContext("Your OTP is 482910"))

        // False-positive checks: times, dates, prices, version numbers untouched
        assertEquals("10:30 AM", Redactor.redactText("10:30 AM"))
        assertEquals("28/11/2026", Redactor.redactText("28/11/2026"))
        assertEquals("₹499.00", Redactor.redactText("₹499.00"))
        assertEquals("v2.24.18", Redactor.redactText("v2.24.18"))
    }

    @Test
    fun normalizer_caps_at_60_elements_and_sets_truncated() {
        val nodes = (0 until 75).map { idx ->
            ScreenNormalizer.RawNode(
                text = "Row $idx",
                desc = null,
                viewId = null,
                role = "text",
                boundsNorm = listOf(0.1, 0.1, 0.9, 0.2),
                clickable = true,
                checked = null,
                visible = true,
            )
        }
        val snap = ScreenNormalizer.normalizeAndRedact("s1", "com.whatsapp", null, nodes)!!
        assertEquals(60, snap.elements.size)
        assertTrue(snap.truncated)
    }

    @Test
    fun normalizer_prioritizes_clickable_labelled_target_before_cap() {
        val nodes = (0 until 80).map { idx ->
            ScreenNormalizer.RawNode(
                text = if (idx == 75) "Continue" else "Decorative row $idx",
                desc = null,
                viewId = if (idx == 75) "continue_button" else null,
                role = "text",
                boundsNorm = listOf(0.1, 0.1, 0.9, 0.2),
                clickable = idx == 75,
                checked = null,
                visible = true,
            )
        }

        val snap = ScreenNormalizer.normalizeAndRedact("s1", "com.example", null, nodes)!!

        assertTrue(snap.truncated)
        assertEquals(60, snap.elements.size)
        assertTrue(snap.elements.any { it.text == "Continue" && it.clickable })
    }

    @Test
    fun debouncer_and_signature_ignore_typing_burst_and_own_overlay() {
        val debouncer = EventDebouncer(windowDebounceMs = 300L, contentDebounceMs = 400L)
        assertFalse(debouncer.shouldProcess("ai.saarthi", isWindowStateChange = true, nowMs = 1000L))
        assertTrue(debouncer.shouldProcess("com.whatsapp", isWindowStateChange = false, nowMs = 1000L))
        assertFalse(debouncer.shouldProcess("com.whatsapp", isWindowStateChange = false, nowMs = 1100L))

        val els = listOf(
            RedactedElement("e0", "Chats", null, null, "text", listOf(0f, 0f, 1f, 0.1f), "top_left", true, true)
        )
        val sig1 = ScreenSignature.compute("com.whatsapp", "HomeActivity", els)
        val sig2 = ScreenSignature.compute("com.whatsapp", "HomeActivity", els)
        val sig3 = ScreenSignature.compute("com.whatsapp", "SettingsActivity", els)
        assertEquals(sig1, sig2)
        assertNotEquals(sig1, sig3)
    }
}
