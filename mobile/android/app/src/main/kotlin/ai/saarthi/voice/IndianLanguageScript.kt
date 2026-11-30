package ai.saarthi.voice

import java.util.Locale

/**
 * Unicode script-aware language verification for TTS and captions.
 * Prevents romanized/Tanglish/Hinglish text from being sent to a non-Latin TTS locale,
 * while preserving code-switched Indic text ("amount यहाँ भरिए" -> hi-IN).
 */
object IndianLanguageScript {

    const val DEFAULT = "en-IN"

    val SUPPORTED = linkedSetOf(
        "en-IN", "hi-IN", "ta-IN", "te-IN", "kn-IN",
        "ml-IN", "mr-IN", "bn-IN", "gu-IN", "pa-IN",
    )

    private val NATIVE_NAME = mapOf(
        "en-IN" to "English",
        "hi-IN" to "हिन्दी",
        "ta-IN" to "தமிழ்",
        "te-IN" to "తెలుగు",
        "kn-IN" to "ಕನ್ನಡ",
        "ml-IN" to "മലയാളം",
        "mr-IN" to "मराठी",
        "bn-IN" to "বাংলা",
        "gu-IN" to "ગુજરાતી",
        "pa-IN" to "ਪੰਜਾਬੀ",
    )

    private val SCRIPT = mapOf(
        "en-IN" to Character.UnicodeScript.LATIN,
        "hi-IN" to Character.UnicodeScript.DEVANAGARI,
        "mr-IN" to Character.UnicodeScript.DEVANAGARI,
        "ta-IN" to Character.UnicodeScript.TAMIL,
        "te-IN" to Character.UnicodeScript.TELUGU,
        "kn-IN" to Character.UnicodeScript.KANNADA,
        "ml-IN" to Character.UnicodeScript.MALAYALAM,
        "bn-IN" to Character.UnicodeScript.BENGALI,
        "gu-IN" to Character.UnicodeScript.GUJARATI,
        "pa-IN" to Character.UnicodeScript.GURMUKHI,
    )

    private val CODE_FOR_SCRIPT: Map<Character.UnicodeScript, String> = mapOf(
        Character.UnicodeScript.LATIN to "en-IN",
        Character.UnicodeScript.DEVANAGARI to "hi-IN",
        Character.UnicodeScript.TAMIL to "ta-IN",
        Character.UnicodeScript.TELUGU to "te-IN",
        Character.UnicodeScript.KANNADA to "kn-IN",
        Character.UnicodeScript.MALAYALAM to "ml-IN",
        Character.UnicodeScript.BENGALI to "bn-IN",
        Character.UnicodeScript.GUJARATI to "gu-IN",
        Character.UnicodeScript.GURMUKHI to "pa-IN",
    )

    fun normalize(code: String?): String {
        val raw = code?.trim()?.replace('_', '-') ?: return DEFAULT
        if (raw.isEmpty()) return DEFAULT
        if (raw.equals("ta_mixed", ignoreCase = true) || raw.equals("ta-mixed", ignoreCase = true)) {
            return "ta-IN"
        }
        SUPPORTED.firstOrNull { it.equals(raw, ignoreCase = true) }?.let { return it }
        val base = raw.substringBefore('-').lowercase()
        return SUPPORTED.firstOrNull { it.substringBefore('-') == base } ?: DEFAULT
    }

    fun nativeName(code: String): String = NATIVE_NAME[normalize(code)] ?: code

    /**
     * Counts every character of each Unicode script (including combining vowel signs/matras
     * so Devanagari/Tamil strings are never undercounted).
     */
    fun scriptsIn(text: String): Map<Character.UnicodeScript, Int> {
        val counts = HashMap<Character.UnicodeScript, Int>()
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            val script = runCatching { Character.UnicodeScript.of(cp) }.getOrNull() ?: continue
            if (script == Character.UnicodeScript.COMMON ||
                script == Character.UnicodeScript.UNKNOWN ||
                script == Character.UnicodeScript.INHERITED
            ) continue
            counts[script] = (counts[script] ?: 0) + 1
        }
        return counts
    }

    /**
     * Presence-not-majority reconciliation:
     * - If the claimed script appears anywhere in [text], keep it (supports code-switching).
     * - Else if another Indic script appears, use that Indic script's language code.
     * - Else fall back to en-IN (so romanized text is spoken cleanly).
     */
    fun reconcile(text: String, claimed: String?): String {
        val claim = normalize(claimed)
        val present = scriptsIn(text)
        if (present.isEmpty()) return claim

        SCRIPT[claim]?.let { expected ->
            if (present.containsKey(expected)) return claim
        }

        val indic = present.entries
            .filter { it.key != Character.UnicodeScript.LATIN }
            .maxByOrNull { it.value }
            ?.key
        if (indic != null) {
            CODE_FOR_SCRIPT[indic]?.let { return it }
        }
        return DEFAULT
    }

    fun safeTtsLocale(text: String, claimed: Locale): Locale {
        val reconciled = reconcile(text, claimed.toLanguageTag())
        val parts = reconciled.split('-')
        return if (parts.size >= 2) Locale(parts[0], parts[1]) else Locale(reconciled)
    }
}
