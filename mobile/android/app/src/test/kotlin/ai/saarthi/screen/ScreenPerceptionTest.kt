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

    @Test
    fun normalizer_preserves_non_clickable_labels_and_scrollable_and_ancestor() {
        val nodes = listOf(
            ScreenNormalizer.RawNode(
                text = "Display settings",
                desc = null,
                viewId = "id/header_title",
                role = "text",
                boundsNorm = listOf(0.05, 0.1, 0.9, 0.16),
                clickable = false,
                checked = null,
                visible = true,
                scrollable = false,
                clickableAncestorId = null,
            ),
            ScreenNormalizer.RawNode(
                text = null,
                desc = "Settings list",
                viewId = "id/recycler",
                role = "container",
                boundsNorm = listOf(0.0, 0.2, 1.0, 0.9),
                clickable = false,
                checked = null,
                visible = true,
                scrollable = true,
                clickableAncestorId = null,
            ),
            ScreenNormalizer.RawNode(
                text = "Captions",
                desc = null,
                viewId = "id/captions_label",
                role = "text",
                boundsNorm = listOf(0.1, 0.3, 0.8, 0.36),
                clickable = false,
                checked = null,
                visible = true,
                scrollable = false,
                clickableAncestorId = "e0",
            ),
        )
        val snap = ScreenNormalizer.normalizeAndRedact("s2", "com.google.android.youtube", null, nodes)!!
        assertEquals(3, snap.elements.size)
        assertFalse(snap.elements[0].clickable)
        assertFalse(snap.elements[0].scrollable)
        assertTrue(snap.elements[1].scrollable)
        assertEquals("e0", snap.elements[2].clickableAncestorId)
    }

    @Test
    fun fuzzyFingerprint_matches_renamed_and_extra_banner_but_rejects_unrelated() {
        val base = (0 until 8).map { i ->
            RedactedElement("e$i", "Item $i", null, "id/row_$i", "button", listOf(0f, 0f, 1f, 0.1f), "middle_center", true, true)
        }
        val renamed = (0 until 8).map { i ->
            RedactedElement("e$i", "Renamed $i", null, "id/row_$i", "button", listOf(0f, 0f, 1f, 0.1f), "middle_center", true, true)
        }
        val withBanner = base + RedactedElement("eb", "Promo", null, "id/promo", "text", listOf(0f, 0.8f, 1f, 0.9f), "bottom_center", false, true)
        val unrelated = (0 until 5).map { i ->
            RedactedElement("u$i", "Switch $i", null, "id/sw_$i", "switch", listOf(0f, 0f, 1f, 0.1f), "middle_center", true, true)
        }

        val tBase = FuzzyScreenFingerprint.computeTokens(base)
        val tRenamed = FuzzyScreenFingerprint.computeTokens(renamed)
        val tBanner = FuzzyScreenFingerprint.computeTokens(withBanner)
        val tUnrelated = FuzzyScreenFingerprint.computeTokens(unrelated)

        assertEquals(1.0, FuzzyScreenFingerprint.jaccardSimilarity(tBase, tRenamed), 0.001)
        assertTrue(FuzzyScreenFingerprint.jaccardSimilarity(tBase, tBanner) >= 0.8)
        assertTrue(FuzzyScreenFingerprint.jaccardSimilarity(tBase, tUnrelated) < 0.8)
    }
}
