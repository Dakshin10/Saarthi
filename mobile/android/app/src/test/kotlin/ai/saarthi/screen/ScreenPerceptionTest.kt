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

    @Test
    fun s3_hintText_fallback_typeSystem_redaction_and_instant_transition_gate() {
        // 1. hintText fallback for empty fields
        assertEquals("Where to?", ScreenNormalizer.resolveNodeText(null, "Where to?"))
        assertEquals("Where to?", ScreenNormalizer.resolveNodeText("   ", "Where to?"))
        assertEquals("Bengaluru", ScreenNormalizer.resolveNodeText("Bengaluru", "Where to?"))

        // 2. TYPE_SYSTEM window passes through the exact same redaction & deny-list
        val systemNodes = listOf(
            ScreenNormalizer.RawNode(
                text = "Allow PhonePe 9876543210?",
                desc = null,
                viewId = "android:id/message",
                role = "text",
                boundsNorm = listOf(0.1, 0.4, 0.9, 0.5),
                clickable = false,
                checked = null,
                visible = true,
            )
        )
        val sysSnap = ScreenNormalizer.normalizeAndRedact("sys_1", "com.android.systemui", "SystemDialog", systemNodes)!!
        assertEquals("Allow PhonePe [phone]?", sysSnap.elements.first().text)
        assertTrue(ScreenNormalizer.isDenyListedPackage("com.phonepe.app"))
        val denySysSnap = ScreenNormalizer.normalizeAndRedact("sys_2", "com.phonepe.app", "Dialog", systemNodes)!!
        assertTrue(denySysSnap.isSensitive)

        // 3. Two-gate transition: instant clear when unsettled + sig diverges, resolve only when settled
        val debouncer = EventDebouncer(ownPackage = "ai.saarthi.debug")
        assertFalse(debouncer.shouldProcess("ai.saarthi.debug", isWindowStateChange = true, nowMs = 1000L))
        val gateUnsettled = debouncer.evaluateTransitionGate(
            hasHighlight = true,
            currentSig = "com.whatsapp|SettingsActivity",
            lastHighlightSig = "com.whatsapp|HomeActivity",
            settled = false,
        )
        assertTrue(gateUnsettled.clearInstant)
        assertFalse(gateUnsettled.resolveNow)

        val gateSettled = debouncer.evaluateTransitionGate(
            hasHighlight = true,
            currentSig = "com.whatsapp|SettingsActivity",
            lastHighlightSig = "com.whatsapp|HomeActivity",
            settled = true,
        )
        assertTrue(gateSettled.resolveNow)
    }

    @Test
    fun redactor_masks_whatsapp_chat_rows_unless_matching_target_label() {
        val nodes = listOf(
            ScreenNormalizer.RawNode(
                text = "Amma",
                desc = null,
                viewId = "com.whatsapp:id/conversations_row_contact_name",
                role = "text",
                boundsNorm = listOf(0.1, 0.2, 0.6, 0.25),
                clickable = true,
                checked = null,
                visible = true,
            ),
            ScreenNormalizer.RawNode(
                text = "Reached home safely",
                desc = null,
                viewId = "com.whatsapp:id/conversations_row_message",
                role = "text",
                boundsNorm = listOf(0.1, 0.26, 0.8, 0.3),
                clickable = false,
                checked = null,
                visible = true,
            ),
            ScreenNormalizer.RawNode(
                text = "Settings",
                desc = null,
                viewId = "com.whatsapp:id/title",
                role = "text",
                boundsNorm = listOf(0.1, 0.4, 0.5, 0.45),
                clickable = true,
                checked = true,
                visible = true,
            ),
        )
        val masked = ScreenNormalizer.normalizeAndRedact(
            snapshotId = "wa_1",
            packageName = "com.whatsapp",
            windowClass = "HomeActivity",
            rawNodes = nodes,
            allowedTargetLabels = setOf("Settings"),
        )!!
        assertEquals("[contact]", masked.elements[0].text)
        assertEquals("[message]", masked.elements[1].text)
        assertEquals("Settings", masked.elements[2].text)
        assertEquals(true, masked.elements[2].checked)

        // When target label explicitly matches contact, it is preserved for resolution
        val allowed = ScreenNormalizer.normalizeAndRedact(
            snapshotId = "wa_2",
            packageName = "com.whatsapp",
            windowClass = "HomeActivity",
            rawNodes = nodes,
            allowedTargetLabels = setOf("Amma"),
        )!!
        assertEquals("Amma", allowed.elements[0].text)
        assertEquals("[message]", allowed.elements[1].text)
    }

    @Test
    fun backendClient_sends_sensitive_event_with_zero_elements() {
        val sensitiveSnap = RedactedSnapshot(
            snapshotId = "sens_1",
            packageName = "com.phonepe.app",
            windowClass = "PayActivity",
            elements = listOf(
                RedactedElement("e0", "Pay ₹500", null, "pay_btn", "button", listOf(0.1f, 0.8f, 0.9f, 0.9f), "bottom_center", true, true),
            ),
            truncated = false,
            imeVisible = false,
            uiLocaleGuess = "en",
            signature = "sig_sens",
            isSensitive = true,
        )
        val client = ai.saarthi.net.BackendClient("https://api.example.com", ai.saarthi.net.TokenStore())
        val payload = client.buildEventPayload(
            eventSeq = 3,
            eventType = "SCREEN_CHANGED",
            snapshot = sensitiveSnap,
        )
        assertEquals("SENSITIVE", payload.getString("type"))
        assertTrue(payload.getJSONObject("sensitive").getBoolean("entered"))
        val screenJson = payload.getJSONObject("screen")
        assertTrue(screenJson.getBoolean("sensitive"))
        assertEquals(0, screenJson.getJSONArray("elements").length())
    }

    @Test
    fun perceptionStrategy_prefers_accessibility_and_blocks_sensitive() {
        val btn = RedactedElement("e0", "Settings", null, "settings", "text", listOf(0.1f, 0.2f, 0.9f, 0.3f), "top_center", true, true)
        val normalSnap = RedactedSnapshot("p1", "com.whatsapp", "HomeActivity", listOf(btn), false, false, "en", "sig1", isSensitive = false)
        val sensSnap = normalSnap.copy(isSensitive = true)

        val dSens = PerceptionStrategy.decide(sensSnap, btn, confidence = 100, ambiguous = false)
        assertEquals(PerceptionStrategy.Mode.SENSITIVE_BLOCKED, dSens.mode)
        assertFalse(dSens.needsPixels)
        assertFalse(PerceptionStrategy.isSatisfiable(dSens, visionAvailable = true))

        val dA11y = PerceptionStrategy.decide(normalSnap, btn, confidence = 80, ambiguous = false)
        assertEquals(PerceptionStrategy.Mode.ACCESSIBILITY_ONLY, dA11y.mode)
        assertFalse(dA11y.needsPixels)

        val dHybrid = PerceptionStrategy.decide(normalSnap, btn, confidence = 40, ambiguous = true)
        assertEquals(PerceptionStrategy.Mode.HYBRID, dHybrid.mode)
        assertTrue(dHybrid.needsPixels)
        assertTrue(PerceptionStrategy.isSatisfiable(dHybrid, visionAvailable = false))

        val dVision = PerceptionStrategy.decide(normalSnap, null, confidence = 0, ambiguous = false, selectedText = "")
        assertEquals(PerceptionStrategy.Mode.VISION_ONLY, dVision.mode)
        assertTrue(dVision.needsPixels)
        assertFalse(PerceptionStrategy.isSatisfiable(dVision, visionAvailable = false))
        assertTrue(PerceptionStrategy.isSatisfiable(dVision, visionAvailable = true))
    }
}
