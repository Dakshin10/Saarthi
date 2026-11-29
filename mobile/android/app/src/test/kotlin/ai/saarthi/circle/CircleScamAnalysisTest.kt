package ai.saarthi.circle

import ai.saarthi.screen.PerceptionStrategy
import ai.saarthi.screen.RedactedElement
import ai.saarthi.screen.RedactedSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CircleScamAnalysisTest {

    @Test
    fun legitimate_otp_messages_with_do_not_share_do_not_warn_across_languages() {
        val legitCases = listOf(
            "en" to "Your HDFC Bank OTP is 482910 for txn of Rs 500. Do not share this OTP with anyone.",
            "hi" to "आपका SBI ओटीपी है 918273। कृपया इसे किसी से साझा न करें।",
            "ta" to "உங்கள் OTP 736251. இதை யாருடனும் பகிர வேண்டாம்.",
            "ta" to "Ungal bank OTP 554433. Idhai yaaridamum share pannathinga.",
        )

        for ((lang, msg) in legitCases) {
            val res = ScamFeatureExtractor.assessCircledNodes(listOf(msg), lang)
            assertEquals("Expected LOW_UNCERTAIN for '$msg'", ScamFeatureExtractor.RiskLevel.LOW_UNCERTAIN, res.riskLevel)
            assertFalse("Must not flag asksToShareSecret for '$msg'", res.signals.asksToShareSecret)
            assertTrue("Must detect warnsNotToShare for '$msg'", res.signals.warnsNotToShare)
            assertFalse("Never say 'safe' in guidance: ${res.guidanceText}", res.guidanceText.lowercase().contains("safe"))
        }
    }

    @Test
    fun scam_messages_trigger_elevated_or_high_and_emit_brand_id_not_domain() {
        val scamCases = listOf(
            "en" to "Urgent: Your SBI account blocked! Update KYC at https://sbi-kyc-update.xyz/login or share your OTP 482910.",
            "hi" to "आपका खाता बंद होने वाला है। तुरंत bit.ly/kyc123 पर जाएँ या अपना ओटीपी बताएं।",
            "ta" to "உங்கள் கணக்கு முடக்கப்பட்டது. உடனடியாக AnyDesk install செய்து OTP சொல்லுங்கள்.",
        )

        for ((lang, msg) in scamCases) {
            val res = ScamFeatureExtractor.assessCircledNodes(listOf(msg), lang)
            assertTrue(
                "Expected ELEVATED or HIGH for '$msg', got ${res.riskLevel}",
                res.riskLevel == ScamFeatureExtractor.RiskLevel.HIGH ||
                    res.riskLevel == ScamFeatureExtractor.RiskLevel.ELEVATED,
            )
            assertFalse("Never say 'safe': ${res.guidanceText}", res.guidanceText.lowercase().contains("safe"))
        }

        val sbiRes = ScamFeatureExtractor.assessCircledNodes(listOf(scamCases[0].second), "en")
        assertEquals(ScamFeatureExtractor.BrandId.SBI, sbiRes.signals.domainLookalike)
        assertTrue(sbiRes.signals.asksToShareSecret)
        assertTrue(sbiRes.signals.hasSuspiciousTld)
    }

    @Test
    fun pre_redaction_leak_test_raw_pii_never_appears_in_output_or_signals() {
        val rawPhone = "9876543210"
        val rawOtp = "482910"
        val rawUrl = "https://evil-sbi-kyc.xyz/steal?token=secret99"
        val rawUpi = "fraudster@okaxis"
        val msg = "Call $rawPhone or pay $rawUpi at $rawUrl and share OTP $rawOtp immediately"

        val res = ScamFeatureExtractor.assessCircledNodes(listOf(msg), "en")
        val combinedOutput = "${res.redactedText}\n${res.guidanceText}\n${res.signals}"

        assertFalse(combinedOutput.contains(rawPhone))
        assertFalse(combinedOutput.contains(rawOtp))
        assertFalse(combinedOutput.contains(rawUrl))
        assertFalse(combinedOutput.contains("evil-sbi-kyc.xyz"))
        assertFalse(combinedOutput.contains(rawUpi))
        assertTrue(res.redactedText.contains("[phone]"))
        assertTrue(res.redactedText.contains("[link]"))
        assertTrue(res.redactedText.contains("[upi]"))
    }

    @Test
    fun circleSession_allows_messaging_otp_context_but_blocks_banking_and_passwords() {
        val session = CircleSession()
        val circle = listOf(SelectionPoint(50, 50), SelectionPoint(450, 250))

        // 1. Messaging app with OTP context -> ALLOWED (accessibility-text-only, signals + redacted text)
        val waEl = RedactedElement("e0", "Your OTP is [otp]. Do not share.", null, "msg", "text", listOf(0.05f, 0.05f, 0.4f, 0.2f), "top_left", true, true)
        val waSnap = RedactedSnapshot("s1", "com.whatsapp", "Conversation", listOf(waEl), false, false, "en", "sig1", isSensitive = true)
        val waPlaced = listOf(
            CircleSession.PlacedNode(waEl, SelectionBox(60, 60, 400, 200), "Your OTP is 482910. Do not share with anyone.", isPassword = false),
            CircleSession.PlacedNode(
                RedactedElement("e1", "Outside node", null, null, "text", listOf(0.1f, 0.8f, 0.9f, 0.9f), "bottom_center", false, true),
                SelectionBox(100, 1800, 900, 2000),
                "Unrelated share your OTP scam outside circle",
                isPassword = false,
            ),
        )
        val waResult = session.analyzeSelection(circle, SelectionShape.CIRCLE, waSnap, waPlaced, "en")
        assertEquals(PerceptionStrategy.Mode.ACCESSIBILITY_ONLY, waResult.decision.mode)
        assertNull(waResult.blockedMessage)
        assertNotNull(waResult.assessment)
        // Outside node must NOT affect circled assessment
        assertEquals(ScamFeatureExtractor.RiskLevel.LOW_UNCERTAIN, waResult.assessment!!.riskLevel)

        // 2. Banking/UPI package -> SENSITIVE_BLOCKED
        val upiSnap = waSnap.copy(packageName = "com.phonepe.app")
        val upiResult = session.analyzeSelection(circle, SelectionShape.CIRCLE, upiSnap, waPlaced, "en")
        assertEquals(PerceptionStrategy.Mode.SENSITIVE_BLOCKED, upiResult.decision.mode)
        assertNotNull(upiResult.blockedMessage)
        assertNull(upiResult.assessment)

        // 3. Password field -> SENSITIVE_BLOCKED
        val pwdPlaced = listOf(CircleSession.PlacedNode(waEl, SelectionBox(60, 60, 400, 200), "secret123", isPassword = true))
        val pwdResult = session.analyzeSelection(circle, SelectionShape.CIRCLE, waSnap.copy(isSensitive = false), pwdPlaced, "en")
        assertEquals(PerceptionStrategy.Mode.SENSITIVE_BLOCKED, pwdResult.decision.mode)
        assertNull(pwdResult.assessment)
    }
}
