package ai.saarthi.circle

import ai.saarthi.overlay.GuidedStrings
import ai.saarthi.screen.Redactor

/**
 * On-device scam feature extractor (S7).
 *
 * - Input: raw text of ONLY the circled UI nodes, read on explicit user action.
 * - Extracts non-PII weighted ScamSignals in memory and discards raw text immediately.
 * - Splits "asks to share secret" from "delivers OTP" and "warns not to share".
 * - Never outputs "safe"; always includes uncertainty wording.
 */
object ScamFeatureExtractor {

    enum class BrandId {
        SBI, HDFC, ICICI, AXIS, PAYTM, PHONEPE, GPAY, UIDAI, AMAZON, FLIPKART
    }

    enum class RiskLevel {
        LOW_UNCERTAIN,
        ELEVATED,
        HIGH,
    }

    data class ScamSignals(
        val asksToShareSecret: Boolean,
        val deliversOtp: Boolean,
        val warnsNotToShare: Boolean,
        val hasUrgencyCue: Boolean,
        val hasUrl: Boolean,
        val isShortener: Boolean,
        val isIpLiteral: Boolean,
        val hasSuspiciousTld: Boolean,
        val domainLookalike: BrandId?,
        val asksForRemoteAccessApp: Boolean,
        val hasPhoneNumber: Boolean,
        val hasUpiId: Boolean,
        val riskScore: Int,
    )

    data class ScamAssessment(
        val signals: ScamSignals,
        val riskLevel: RiskLevel,
        val redactedText: String,
        val guidanceText: String,
    )

    private val URL_REGEX = Regex("""https?://[^\s]+|www\.[^\s]+""", RegexOption.IGNORE_CASE)
    private val IP_URL_REGEX = Regex("""https?://\d{1,3}(?:\.\d{1,3}){3}""", RegexOption.IGNORE_CASE)
    private val SHORTENER_REGEX = Regex("""\b(?:bit\.ly|tinyurl\.com|cutt\.ly|t\.co|rb\.gy|is\.gd)/""", RegexOption.IGNORE_CASE)
    private val SUSPICIOUS_TLD_REGEX = Regex("""[a-z0-9\-]+\.(?:xyz|top|click|tk|ml|ga|cf|gq|buzz|info)\b""", RegexOption.IGNORE_CASE)
    private val PHONE_REGEX = Regex("""(?<!\d)[6-9]\d{9}(?!\d)""")
    private val UPI_REGEX = Regex("""[a-zA-Z0-9.\-_]{2,256}@[a-zA-Z]{2,64}""")
    private val OTP_DELIVERY_REGEX = Regex(
        """\b(?:your\s+otp\s+is|otp\s+is|otp\s+for|one\s+time\s+password\s+is|verification\s+code\s+is)\b|ओटीपी\s+है|உங்கள்\s+otp""",
        RegexOption.IGNORE_CASE,
    )

    private val WARNS_NOT_TO_SHARE_PHRASES = listOf(
        "do not share", "don't share", "never share", "not share", "do not disclose",
        "never ask for otp", "never asks for otp",
        "साझा न करें", "शेयर न करें", "किसी को न बताएं", "मत बताएं", "मत साझा करें",
        "பகிர வேண்டாம்", "பகிராதீர்கள்", "சொல்ல வேண்டாம்", "share pannathinga", "sollathinga",
    )

    private val ASK_SHARE_SECRET_PHRASES = listOf(
        "share your otp", "share otp", "send your otp", "send otp", "tell me the otp", "tell otp",
        "enter your otp here", "forward otp", "share pin", "send pin", "enter upi pin",
        "share password", "verify otp on call", "give me otp", "otp please",
        "ओटीपी बताएं", "ओटीपी भेजें", "पिन बताएं", "otp bhejo", "otp batao", "otp share",
        "otp அனுப்புங்கள்", "otp சொல்லுங்கள்", "pin சொல்லுங்கள்", "otp anuppunga", "otp sollunga",
    )

    private val URGENCY_PHRASES = listOf(
        "account blocked", "account suspended", "kyc expired", "kyc update", "verify immediately",
        "last warning", "urgent action", "within 24 hours", "will be blocked", "sim blocked",
        "खाता बंद", "केवाईसी", "तुरंत", "अंतिम चेतावनी",
        "கணக்கு முடக்கப்பட்டது", "உடனடியாக", "கடைசி எச்சரிக்கை",
    )

    private val REMOTE_ACCESS_APPS = listOf(
        "anydesk", "teamviewer", "quicksupport", "rustdesk", "screen share", "screenshare",
    )

    private val BRAND_DOMAINS: Map<BrandId, Pair<List<String>, Set<String>>> = mapOf(
        BrandId.SBI to (listOf("sbi", "onlinesbi") to setOf("sbi.co.in", "onlinesbi.sbi", "bank.sbi")),
        BrandId.HDFC to (listOf("hdfc") to setOf("hdfcbank.com")),
        BrandId.ICICI to (listOf("icici") to setOf("icicibank.com")),
        BrandId.AXIS to (listOf("axisbank", "axis") to setOf("axisbank.com")),
        BrandId.PAYTM to (listOf("paytm") to setOf("paytm.com")),
        BrandId.PHONEPE to (listOf("phonepe") to setOf("phonepe.com")),
        BrandId.GPAY to (listOf("gpay", "googlepay") to setOf("pay.google.com")),
        BrandId.UIDAI to (listOf("uidai", "aadhaar") to setOf("uidai.gov.in")),
        BrandId.AMAZON to (listOf("amazon") to setOf("amazon.in", "amazon.com")),
        BrandId.FLIPKART to (listOf("flipkart") to setOf("flipkart.com")),
    )

    fun assessCircledNodes(
        circledNodesRawText: List<String>,
        language: String = "en",
    ): ScamAssessment {
        return try {
            val joined = circledNodesRawText
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .joinToString(" ")
            val lower = joined.lowercase()

            val warnsNoShare = WARNS_NOT_TO_SHARE_PHRASES.any { it in lower }
            val asksSecretRaw = ASK_SHARE_SECRET_PHRASES.any { it in lower }
            val asksToShareSecret = asksSecretRaw && !warnsNoShare
            val deliversOtp = OTP_DELIVERY_REGEX.containsMatchIn(lower)
            val hasUrgency = URGENCY_PHRASES.any { it in lower }

            val urls = URL_REGEX.findAll(joined).map { it.value }.toList()
            val hasUrl = urls.isNotEmpty()
            val isShortener = urls.any { SHORTENER_REGEX.containsMatchIn(it) }
            val isIpLiteral = urls.any { IP_URL_REGEX.containsMatchIn(it) }
            val hasSuspiciousTld = urls.any { SUSPICIOUS_TLD_REGEX.containsMatchIn(it) }
            val domainLookalike = detectBrandLookalike(urls)

            val asksRemote = REMOTE_ACCESS_APPS.any { it in lower }
            val hasPhone = PHONE_REGEX.containsMatchIn(joined)
            val hasUpi = UPI_REGEX.containsMatchIn(joined)

            var score = 0
            if (asksToShareSecret) score += 50
            if (asksRemote) score += 55
            if (hasUrgency) score += 25
            if (isShortener) score += 25
            if (isIpLiteral) score += 35
            if (hasSuspiciousTld) score += 25
            if (domainLookalike != null) score += 35
            if (warnsNoShare) score -= 35
            val clampedScore = score.coerceIn(0, 100)

            val level = when {
                clampedScore >= 50 -> RiskLevel.HIGH
                clampedScore >= 25 -> RiskLevel.ELEVATED
                else -> RiskLevel.LOW_UNCERTAIN
            }

            val signals = ScamSignals(
                asksToShareSecret = asksToShareSecret,
                deliversOtp = deliversOtp,
                warnsNotToShare = warnsNoShare,
                hasUrgencyCue = hasUrgency,
                hasUrl = hasUrl,
                isShortener = isShortener,
                isIpLiteral = isIpLiteral,
                hasSuspiciousTld = hasSuspiciousTld,
                domainLookalike = domainLookalike,
                asksForRemoteAccessApp = asksRemote,
                hasPhoneNumber = hasPhone,
                hasUpiId = hasUpi,
                riskScore = clampedScore,
            )

            val redacted = sanitizeTextForCloud(joined)
            val guidance = formatGuidance(level, language)
            ScamAssessment(
                signals = signals,
                riskLevel = level,
                redactedText = redacted,
                guidanceText = guidance,
            )
        } catch (_: Throwable) {
            // Fail closed: never include raw input text in error or exception messages.
            throw IllegalStateException("Scam feature extraction failed safely")
        }
    }

    internal fun sanitizeTextForCloud(raw: String): String {
        val noUrls = URL_REGEX.replace(raw, "[link]")
        val redacted = Redactor.redactText(noUrls)
        // Also mask standalone 4-8 digit OTP codes in OTP context so raw OTP never leaves device
        return if (Redactor.isSensitiveOtpContext(raw)) {
            redacted.replace(Regex("""\b\d{4,8}\b"""), "[otp]")
        } else {
            redacted
        }
    }

    private fun detectBrandLookalike(urls: List<String>): BrandId? {
        for (url in urls) {
            val host = url.lowercase()
                .removePrefix("https://")
                .removePrefix("http://")
                .substringBefore('/')
                .substringBefore(':')
            for ((brand, pair) in BRAND_DOMAINS) {
                val (tokens, officialHosts) = pair
                if (tokens.any { it in host } && officialHosts.none { host == it || host.endsWith(".$it") }) {
                    return brand
                }
            }
        }
        return null
    }

    private fun formatGuidance(level: RiskLevel, language: String): String {
        val lang = GuidedStrings.normalizeLang(language)
        return when (level) {
            RiskLevel.HIGH -> when (lang) {
                "ta" -> "எச்சரிக்கை: இது மோசடி அறிகுறிகளைக் காட்டுகிறது (OTP/ரகசியம் அல்லது ரிமோட் ஆப்). உறுதிப்படுத்தாமல் பகிர வேண்டாம் — அதிகாரப்பூர்வ ஆப் அல்லது வங்கியில் சரிபார்க்கவும்."
                "hi" -> "चेतावनी: इसमें धोखाधड़ी के संकेत दिख रहे हैं (OTP/पिन या रिमोट ऐप)। बिना पुष्टि साझा न करें — आधिकारिक ऐप या बैंक से जाँचें।"
                else -> "Warning: strong scam signs detected (secret/OTP request or remote access). I can't verify the sender — check directly in the official app or bank."
            }
            RiskLevel.ELEVATED -> when (lang) {
                "ta" -> "கவனம்: இதில் சந்தேகத்திற்கிடமான அறிகுறிகள் உள்ளன (அவசரம் அல்லது இணைப்பு). இது உண்மையானதா என உறுதிப்படுத்த முடியவில்லை — அதிகாரப்பூர்வ ஆப்பில் சரிபார்க்கவும்."
                "hi" -> "सावधान: इसमें संदिग्ध संकेत हैं (जल्दबाज़ी या लिंक)। मैं इसकी पुष्टि नहीं कर सकता — आधिकारिक ऐप या बैंक से जाँचें।"
                else -> "Caution: suspicious signs found (urgency or unverified link). I can't confirm this is genuine — verify directly with the official app or bank."
            }
            RiskLevel.LOW_UNCERTAIN -> when (lang) {
                "ta" -> "தெளிவான மோசடி அறிகுறிகள் இல்லை, ஆனால் இது உண்மையானதா என உறுதிப்படுத்த முடியவில்லை — எப்போதும் அதிகாரப்பூர்வ ஆப்பில் சரிபார்க்கவும்."
                "hi" -> "कोई स्पष्ट धोखाधड़ी संकेत नहीं मिले, लेकिन मैं इसकी पुष्टि नहीं कर सकता — हमेशा आधिकारिक ऐप या बैंक से जाँचें।"
                else -> "No obvious scam patterns found, but I can't confirm this is genuine — always verify directly with the official app or bank."
            }
        }
    }
}
