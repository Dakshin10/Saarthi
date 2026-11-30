package ai.saarthi.resolve

/**
 * Expands step labels into the variants a screen may actually show, so matching does not
 * depend on how a plan phrased the target:
 *  - "Tap Voice call / Audio call" -> "Voice call", "Audio call"
 *  - "Calls, ongoing call"         -> "Calls"   (apps append live state after a comma)
 *  - "Open more options"           -> "more options"
 * The original label is always kept first.
 */
object LabelVariants {
    private val LEADING_VERB = Regex(
        "^(tap|click|press|open|select|choose|turn on|turn off|enable|disable|go to)\\s+(on\\s+|the\\s+)?",
        RegexOption.IGNORE_CASE,
    )
    private val ALTERNATIVES = Regex("\\s+/\\s+|\\s+or\\s+", RegexOption.IGNORE_CASE)
    private const val MIN_VARIANT_CHARS = 2

    fun expand(labels: List<String>): List<String> {
        val out = LinkedHashSet<String>()
        for (raw in labels) {
            val label = raw.trim()
            if (label.isEmpty()) continue
            out.add(label)
            val stripped = label.replace(LEADING_VERB, "").trim()
            for (alt in stripped.split(ALTERNATIVES)) {
                val v = alt.trim().trimEnd('.', '!')
                if (v.length >= MIN_VARIANT_CHARS) out.add(v)
                val head = v.substringBefore(',').trim()
                if (head.length >= MIN_VARIANT_CHARS) out.add(head)
            }
        }
        return out.toList()
    }
}
