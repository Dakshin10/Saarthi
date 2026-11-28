package ai.saarthi.screen

import java.security.MessageDigest

/**
 * ScreenSignature — stable hash of package + windowClass + sorted top-20 canonical labels.
 * Strips dynamic content (timestamps, unread counts, battery %, chat previews, redacted PII)
 * so the same screen hashes identically across refreshes and accounts.
 */
object ScreenSignature {

    private val DYNAMIC_VIEW_ID_TOKENS = listOf(
        "conversations_row_date",
        "conversations_row_tip_tv",
        "conversations_row_message_count",
        "conversations_row_contact_name",
        "single_msg_tv",
        "msg_from_tv",
        "unread_count",
        "unread_indicator",
        "battery_percent",
        "status_bar_clock",
        "typing_indicator",
        "chat_preview",
        "last_seen",
    )

    private val REDACTION_TOKENS = setOf(
        "[phone]", "[upi]", "[email]", "[card]", "[account]",
        "[aadhaar]", "[contact]", "[message]",
    )

    private val TIME_REGEX = Regex("""\b\d{1,2}:\d{2}(\s?[aApP][mM])?\b""")
    private val DATE_REGEX = Regex("""\b\d{1,2}[/-]\d{1,2}([/-]\d{2,4})?\b""")
    private val RELATIVE_TIME_REGEX = Regex(
        """\b(today|yesterday|just now|\d+\s?(sec|secs|min|mins|hr|hrs|hour|hours|day|days)\s?ago)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val PERCENT_REGEX = Regex("""\b\d{1,3}(\.\d+)?%""")
    private val UNREAD_REGEX = Regex(
        """\b\d+\s+(unread|new)\s+(messages?|chats?|notifications?|emails?)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val STORAGE_OR_METRIC_REGEX = Regex(
        """\b\d+(\.\d+)?\s?(KB|MB|GB|TB|Hz|mAh|Mbps|kbps)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val PURE_COUNTER_REGEX = Regex("""^[+(]?\d+[+)]?$""")
    private val HAS_LETTER_REGEX = Regex("""[\p{L}]""")

    fun canonicalLabel(raw: String?, viewId: String? = null): String? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val vidLower = viewId.orEmpty().lowercase()
        if (DYNAMIC_VIEW_ID_TOKENS.any { it in vidLower }) {
            return null
        }
        val lower = text.lowercase()
        if (lower in REDACTION_TOKENS) return null

        var cleaned = text
        for (tok in REDACTION_TOKENS) {
            cleaned = cleaned.replace(tok, " ", ignoreCase = true)
        }
        cleaned = TIME_REGEX.replace(cleaned, " ")
        cleaned = DATE_REGEX.replace(cleaned, " ")
        cleaned = RELATIVE_TIME_REGEX.replace(cleaned, " ")
        cleaned = PERCENT_REGEX.replace(cleaned, " ")
        cleaned = UNREAD_REGEX.replace(cleaned, " ")
        cleaned = STORAGE_OR_METRIC_REGEX.replace(cleaned, " ")
        cleaned = cleaned.replace(Regex("""\s+"""), " ").trim()

        if (cleaned.isEmpty()) return null
        if (PURE_COUNTER_REGEX.matches(cleaned)) return null
        if (!HAS_LETTER_REGEX.containsMatchIn(cleaned)) return null
        return cleaned
    }

    fun compute(
        packageName: String,
        windowClass: String?,
        elements: List<RedactedElement>,
    ): String {
        val topLabels = elements
            .mapNotNull { el ->
                canonicalLabel(el.text, el.viewId)
                    ?: canonicalLabel(el.contentDesc, el.viewId)
            }
            .distinct()
            .sorted()
            .take(20)
        val raw = buildString {
            append(packageName)
            append('|')
            append(windowClass ?: "")
            append('|')
            append(topLabels.joinToString("|"))
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }
}
