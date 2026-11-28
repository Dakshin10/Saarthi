package ai.saarthi.voice

/**
 * ControlGrammar — matches short spoken commands to control actions.
 *
 * Supported commands (Tamil script / romanized / English):
 *   REPEAT, SLOWER, LOUDER, STOP, BACK, YES, NO, DONE, HELP
 *
 * Rules:
 * - Only matches utterances ≤ 4 words
 * - Requires fuzzy similarity ≥ 0.85
 * - "no, I meant Instagram" must NOT match NO
 *
 * Full implementation in P5.
 */
object ControlGrammar {

    enum class Command { REPEAT, SLOWER, LOUDER, STOP, BACK, YES, NO, DONE, HELP }

    private val phrases: Map<Command, List<String>> = mapOf(
        Command.REPEAT to listOf("repeat", "மீண்டும்", "meendum", "again"),
        Command.SLOWER to listOf("slower", "மெதுவாக", "methuvaga", "slow down"),
        Command.LOUDER to listOf("louder", "சத்தமாக", "satthamaga", "volume up"),
        Command.STOP to listOf("stop", "நிறுத்து", "niruttu", "cancel"),
        Command.BACK to listOf("back", "பின்னால்", "pinnaal", "go back"),
        Command.YES to listOf("yes", "ஆம்", "aam", "aama", "seri", "சரி", "ok"),
        Command.NO to listOf("no", "இல்லை", "illai", "வேண்டாம்", "vendaam"),
        Command.DONE to listOf("done", "முடிந்தது", "mudintathu", "finish"),
        Command.HELP to listOf("help", "உதவி", "udhavi"),
    )

    /**
     * Match a transcript to a control command.
     * Returns null if no confident match (or utterance > 4 words).
     */
    fun match(transcript: String): Command? {
        val words = transcript.trim().split("\\s+".toRegex())
        if (words.size > 4) return null

        val normalized = transcript.trim().lowercase()
        for ((command, candidates) in phrases) {
            for (candidate in candidates) {
                if (tokenRatio(normalized, candidate) >= 0.85f) {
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
