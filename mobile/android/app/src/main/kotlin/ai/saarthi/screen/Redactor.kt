package ai.saarthi.screen

/**
 * Redactor — removes or masks sensitive information from an AccessibilityNode tree.
 *
 * Privacy rules (from 07-privacy-safety-compliance.md §3):
 * - Password fields: never read
 * - OTP near keywords: flagged as sensitive
 * - Indian phone numbers: replaced with [phone]
 * - Card-like numbers: replaced with [card]
 * - IFSC / account / UPI IDs: replaced with [account]
 * - Aadhaar-like numbers: replaced with [aadhaar]
 * - Email addresses: replaced with [email]
 * - WhatsApp chat rows: contact → [contact], message → [message]
 *
 * Invariant G3: BackendClient only accepts RedactedSnapshot.
 * Fails closed: any exception → nothing sent.
 *
 * Full implementation in P7.
 */
object Redactor {

    private val PHONE_REGEX = Regex("""(?<!\d)[6-9]\d{9}(?!\d)""")
    private val CARD_REGEX = Regex("""\b\d{4}[- ]?\d{4}[- ]?\d{4}[- ]?\d{4}\b""")
    private val AADHAAR_REGEX = Regex("""\b\d{4}[- ]?\d{4}[- ]?\d{4}\b""")
    private val IFSC_REGEX = Regex("""\b[A-Z]{4}0[A-Z0-9]{6}\b""")
    private val UPI_REGEX = Regex("""[a-zA-Z0-9.\-_]{2,256}@[a-zA-Z]{2,64}(?![a-zA-Z0-9]|\.[a-zA-Z])""")
    private val EMAIL_REGEX = Regex("""[a-zA-Z0-9._%+\-]+@[a-zA-Z0-9.\-]+\.[a-zA-Z]{2,}""")
    private val OTP_CONTEXT_KEYWORDS = setOf("otp", "one time", "verify", "code", "passcode")

    /**
     * Redact a text string. Returns the redacted string.
     * Apply UPI before email so UPI IDs aren't mislabeled as email.
     */
    fun redactText(raw: String): String {
        var text = raw
        text = UPI_REGEX.replace(text, "[upi]")
        text = EMAIL_REGEX.replace(text, "[email]")
        text = CARD_REGEX.replace(text, "[card]")
        text = IFSC_REGEX.replace(text, "[account]")
        text = AADHAAR_REGEX.replace(text, "[aadhaar]")
        text = PHONE_REGEX.replace(text, "[phone]")
        return text
    }

    /**
     * Returns true if the text looks like it contains a sensitive OTP context.
     */
    fun isSensitiveOtpContext(text: String): Boolean {
        val lower = text.lowercase()
        return OTP_CONTEXT_KEYWORDS.any { it in lower } && lower.any { it.isDigit() }
    }
}
