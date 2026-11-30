package ai.saarthi.voice

/**
 * ControlGrammar — matches short spoken commands to control actions.
 *
 * Supported commands (Tamil script / romanized / English):
 *   REPEAT, SHOW_AGAIN, SLOWER, LOUDER, STOP, BACK, YES, NO, DONE, HELP
 *
 * Rules:
 * - Only matches utterances ≤ 4 words
 * - Requires fuzzy similarity ≥ 0.85
 * - "no, I meant Instagram" must NOT match NO
 *
 * Full implementation in P5.
 */
object ControlGrammar {

    enum class Command { REPEAT, SHOW_AGAIN, SLOWER, LOUDER, STOP, BACK, YES, NO, DONE, HELP }

    private val phrases: Map<Command, List<String>> = mapOf(
        Command.SHOW_AGAIN to listOf(
            "show me again",
            "show again",
            "highlight again",
            "show target",
            "replay",
            "फिर से दिखाओ",
            "दोबारा दिखाओ",
            "phir se dikhao",
            "மீண்டும் காட்டு",
            "meendum kaattu",
        ),
        Command.REPEAT to listOf("repeat", "மீண்டும்", "meendum", "again", "phir se", "dobara", "दोबारा", "फिर से"),
        Command.SLOWER to listOf("slower", "மெதுவாக", "methuvaga", "slow down"),
        Command.LOUDER to listOf("louder", "சத்தமாக", "satthamaga", "volume up"),
        Command.STOP to listOf("stop", "நிறுத்து", "niruttu", "cancel", "ruko", "band karo", "रोको", "बंद करो"),
        Command.BACK to listOf("back", "பின்னால்", "pinnaal", "go back"),
        Command.YES to listOf("yes", "ஆம்", "ஆமா", "aam", "aama", "haan", "ha", "हाँ", "हां", "seri", "சரி", "ok"),
        Command.NO to listOf("no", "இல்லை", "illa", "illai", "nahin", "nahi", "na", "नहीं", "வேண்டாம்", "vendaam"),
        Command.DONE to listOf("done", "முடிந்தது", "mudintathu", "finish"),
        Command.HELP to listOf("help", "உதவி", "udhavi"),
    )

    private val taskOrAppNouns = Regex(
        "(\\b(whatsapp|youtube|settings|wifi|wi-fi|bluetooth|font|caption|open|turn|switch|enable|disable|increase|decrease|make|change|dark|hotspot)\\b|திற|ஆன்|அணை|खोल|बंद|चालू)",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Match a transcript to a control command.
     * Returns null if no confident match, utterance > 4 words, or it contains task/app nouns.
     */
    fun match(transcript: String): Command? {
        val cleaned = transcript.trim().lowercase().replace(Regex("[.,!?।]+$"), "").trim()
        if (cleaned.isEmpty()) return null
        val words = cleaned.split("\\s+".toRegex())
        if (words.size > 4) return null
        if (taskOrAppNouns.containsMatchIn(cleaned)) return null

        for ((command, candidates) in phrases) {
            for (candidate in candidates) {
                val threshold = if (command in setOf(Command.YES, Command.NO, Command.REPEAT, Command.STOP, Command.BACK, Command.HELP)) 1.0f else 0.85f
                if (tokenRatio(cleaned, candidate) >= threshold) {
                    return command
                }
            }
        }
        return null
    }

    /** Simple token-overlap ratio for fuzzy matching. */
    private fun tokenRatio(a: String, b: String): Float {
        if (a == b) return 1.0f
        if (a.isEmpty() || b.isEmpty()) return 0.0f
        val aSet = a.split(" ").toSet()
        val bSet = b.split(" ").toSet()
        val intersection = aSet.intersect(bSet).size
        return intersection.toFloat() / maxOf(aSet.size, bSet.size).toFloat()
    }
}
