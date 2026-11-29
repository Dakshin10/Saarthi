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
    private val UPI_REGEX = Regex("""[a-zA-Z0-9.\-_]{2,256}@[a-zA-Z]{2,64}""")
    private val EMAIL_REGEX = Regex("""[a-zA-Z0-9._%+\-]+@[a-zA-Z0-9.\-]+\.[a-zA-Z]{2,}""")
    private val OTP_CONTEXT_KEYWORDS = setOf("otp", "one time", "verify", "code", "passcode")
    private val CHAT_PACKAGES = setOf(
        "com.whatsapp",
        "com.whatsapp.w4b",
        "org.telegram.messenger",
        "com.google.android.apps.messaging",
    )
    private val CHAT_CONTACT_VIEW_IDS = setOf(
        "conversations_row_contact_name",
        "contact_name",
        "conversation_name",
    )
    private val CHAT_ROW_VIEW_IDS = setOf(
        "conversations_row_message",
        "conversations_row_date",
        "single_msg_tv",
        "conversation_text",
        "msg_from_tv",
    )

    /**
     * Default-deny masking of chat-list row text unless it matches [allowedTargetLabels].
     */
    fun redactChatRowText(
        packageName: String,
        viewId: String?,
        raw: String,
        allowedTargetLabels: Set<String> = emptySet(),
    ): String {
        val redacted = redactText(raw)
        if (packageName !in CHAT_PACKAGES) return redacted
        val idSuffix = viewId?.substringAfterLast('/')?.lowercase().orEmpty()
        val isContact = idSuffix in CHAT_CONTACT_VIEW_IDS || "contact_name" in idSuffix
        val isChatRow = isContact || idSuffix in CHAT_ROW_VIEW_IDS || idSuffix.startsWith("conversations_row")
        if (!isChatRow) return redacted

        val norm = raw.trim().lowercase()
        val allowed = allowedTargetLabels.any { it.trim().lowercase() == norm && norm.isNotEmpty() }
        if (allowed) return redacted
        return if (isContact) "[contact]" else "[message]"
    }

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
