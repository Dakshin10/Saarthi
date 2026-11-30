package ai.saarthi.safety

import ai.saarthi.screen.ScreenNormalizer
import android.text.InputType
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyHardeningTest {

    private fun node(
        text: String? = null,
        desc: String? = null,
        role: String = "text",
        isPassword: Boolean = false,
        inputType: Int = 0,
    ) = ScreenNormalizer.RawNode(
        text = text,
        desc = desc,
        viewId = null,
        role = role,
        boundsNorm = listOf(0.1, 0.2, 0.9, 0.3),
        clickable = true,
        checked = null,
        visible = true,
        isPassword = isPassword,
        inputType = inputType,
    )

    @Test
    fun detects_password_flag_and_numeric_password_input_type() {
        val pwd = SensitiveScreenDetector.evaluate("com.example.app", listOf(node(isPassword = true)))
        assertTrue(pwd.isSensitive)
        assertEquals("password_field", pwd.reason)

        val numPinInput = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        val numPin = SensitiveScreenDetector.evaluate(
            "com.example.app",
            listOf(node(role = "edit_text", inputType = numPinInput)),
        )
        assertTrue(numPin.isSensitive)
        assertEquals("numeric_password_input", numPin.reason)
    }

    @Test
    fun detects_denylisted_packages_and_en_ta_hi_keywords() {
        val upi = SensitiveScreenDetector.evaluate("com.phonepe.app", emptyList())
        assertTrue(upi.isSensitive)
        assertEquals("deny_package", upi.reason)

        val aadhaar = SensitiveScreenDetector.evaluate("com.digilocker.android", emptyList())
        assertTrue(aadhaar.isSensitive)

        assertTrue(SensitiveScreenDetector.evaluate("com.whatsapp", listOf(node(text = "Enter your CVV"))).isSensitive)
        assertTrue(SensitiveScreenDetector.evaluate("com.whatsapp", listOf(node(text = "உங்கள் கடவுச்சொல்"))).isSensitive)
        assertTrue(SensitiveScreenDetector.evaluate("com.whatsapp", listOf(node(text = "अपना पिन दर्ज करें"))).isSensitive)
        assertFalse(SensitiveScreenDetector.evaluate("com.whatsapp", listOf(node(text = "Font size"))).isSensitive)
    }

    @Test
    fun updates_cached_denylist_from_server_json() {
        val json = JSONObject(
            """
            {
              "sensitive_packages": ["com.custom.bank.app"],
              "remote_access_packages": ["com.custom.remote"],
              "sensitive_keywords": ["mpin"]
            }
            """.trimIndent(),
        )
        SafetyConfigCache.updateFromJson(null, json)
        assertTrue("com.custom.bank.app" in SafetyConfigCache.sensitivePackages)
        assertTrue("com.custom.remote" in SafetyConfigCache.remoteAccessPackages)
        assertTrue(SensitiveScreenDetector.evaluate("com.example", listOf(node(text = "Enter MPIN"))).isSensitive)
    }

    @Test
    fun scam_guard_triggers_only_when_call_active_with_payment_or_remote_access_app() {
        // Inactive call -> never triggers
        assertFalse(ScamGuard.evaluate("com.anydesk.anydeskandroid", callActive = false).triggered)

        // Active call + regular app -> does not trigger
        assertFalse(ScamGuard.evaluate("com.whatsapp", callActive = true).triggered)

        // Active call + remote-access app -> triggers with Continue / Stop
        val remoteAlert = ScamGuard.evaluate("com.anydesk.anydeskandroid", callActive = true, language = "en")
        assertTrue(remoteAlert.triggered)
        assertEquals("call_with_remote_access", remoteAlert.reason)
        assertTrue(remoteAlert.speechText.contains("Banks never ask for your PIN"))
        assertEquals("Continue", remoteAlert.continueLabel)
        assertEquals("Stop", remoteAlert.stopLabel)

        // Active call + payment app -> triggers
        val payAlert = ScamGuard.evaluate("com.phonepe.app", callActive = true, language = "en")
        assertTrue(payAlert.triggered)
        assertEquals("call_with_payment_app", payAlert.reason)
    }

    @Test
    fun ignores_passive_pin_chat_and_tamil_back_false_positives() {
        // Passive WhatsApp "Pin chat" and Tamil "பின்" (Back) must NOT trigger hold
        assertFalse(SensitiveScreenDetector.evaluate("com.whatsapp", listOf(node(text = "Pin chat"))).isSensitive)
        assertFalse(SensitiveScreenDetector.evaluate("com.whatsapp", listOf(node(desc = "Pin conversation"))).isSensitive)
        assertFalse(SensitiveScreenDetector.evaluate("com.whatsapp", listOf(node(desc = "பின்"))).isSensitive)

        // Chat preview snippets mentioning OTP/UPI in messages must NOT trigger hold
        val chatPreview = ScreenNormalizer.RawNode(
            text = "Bro send OTP or UPI details later",
            desc = null,
            viewId = "com.whatsapp:id/single_msg_tv",
            role = "text",
            boundsNorm = listOf(0.1, 0.2, 0.9, 0.3),
            clickable = true,
            checked = null,
            visible = true,
            isPassword = false,
            inputType = 0,
        )
        assertFalse(SensitiveScreenDetector.evaluate("com.whatsapp", listOf(chatPreview)).isSensitive)

        // Genuine PIN/security entry prompts MUST still trigger hold
        assertTrue(SensitiveScreenDetector.evaluate("com.whatsapp", listOf(node(text = "Enter your PIN"))).isSensitive)
        assertTrue(SensitiveScreenDetector.evaluate("com.whatsapp", listOf(node(text = "Two-step verification PIN"))).isSensitive)
    }
}
