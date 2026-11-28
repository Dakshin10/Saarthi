package ai.saarthi.crawl

import ai.saarthi.screen.RedactedSnapshot

/**
 * Single configuration source for debug-only BFS crawling:
 * - Exploration bounds (maxDepth=6, maxScreens=300, settleDelayMs=600)
 * - Terminal control classes (never click or toggle)
 * - Multilingual action blocklist (English / Tamil / Hindi)
 * - Sensitive screen policy aligned with backend/app/safety/policy.py
 */
data class CrawlConfig(
    val packageName: String,
    val displayName: String,
    val versionRange: String = "*",
    val oem: String = "aosp",
    val systemLang: String = "en",
    val maxDepth: Int = 6,
    val maxScreens: Int = 300,
    val settleDelayMs: Long = 600L,
    val maxScrollsPerScreen: Int = 2,
)

object CrawlBlocklist {

    enum class SkipReason {
        SAFE,
        TERMINAL_CONTROL,
        BLOCKLISTED_ACTION,
    }

    /** Widget classes recorded structurally as terminal controls without clicking/toggling. */
    val TERMINAL_CLASS_TOKENS: Set<String> = setOf(
        "switch",
        "switchcompat",
        "materialswitch",
        "checkbox",
        "radiobutton",
        "seekbar",
        "edittext",
        "autocompletetextview",
    )

    /**
     * Exact multilingual blocklist phrases & word-boundary Latin terms covering:
     * send, call, video call, pay, request money, delete, clear, block, report,
     * log out, sign out, delete account, change number, uninstall, reset,
     * factory reset, buy, subscribe, post, share, forward, invite.
     */
    val LATIN_WORD_TERMS: Set<String> = setOf(
        "send",
        "call",
        "video call",
        "pay",
        "request money",
        "delete",
        "clear",
        "block",
        "report",
        "log out",
        "logout",
        "sign out",
        "signout",
        "delete account",
        "change number",
        "uninstall",
        "reset",
        "factory reset",
        "buy",
        "subscribe",
        "post",
        "share",
        "forward",
        "invite",
    )

    val INDIC_SUBSTRING_TERMS: Set<String> = setOf(
        // Tamil
        "அனுப்பு",          // send
        "அழை",              // call
        "வீடியோ அழைப்பு",  // video call
        "செலுத்து",        // pay
        "பணம் கேள்",        // request money
        "பணம் கோரு",        // request money
        "நீக்கு",           // delete
        "அழி",              // clear / erase
        "தடு",              // block
        "புகார்",           // report
        "வெளியேறு",         // log out / sign out
        "கணக்கை நீக்கு",    // delete account
        "எண்ணை மாற்று",     // change number
        "நிறுவல் நீக்கு",   // uninstall
        "மீட்டமை",          // reset / factory reset
        "வாங்கு",           // buy
        "சந்தா",            // subscribe
        "பதிவிடு",          // post
        "பகிர்",            // share
        "முன்னனுப்பு",      // forward
        "அழைப்பிதழ்",       // invite
        // Hindi
        "भेजें",            // send
        "कॉल",              // call
        "वीडियो कॉल",       // video call
        "भुगतान",           // pay
        "पैसे मांगें",      // request money
        "हटाएँ",            // delete
        "मिटाएँ",           // delete / clear
        "साफ़ करें",        // clear
        "ब्लॉक",            // block
        "रिपोर्ट",          // report
        "लॉग आउट",          // log out
        "साइन आउट",         // sign out
        "खाता हटाएँ",       // delete account
        "नंबर बदलें",       // change number
        "अनइंस्टॉल",        // uninstall
        "रीसेट",            // reset
        "फ़ैक्टरी रीसेट",   // factory reset
        "खरीदें",           // buy
        "सदस्यता",          // subscribe
        "पोस्ट",            // post
        "शेयर",             // share
        "फ़ॉरवर्ड",         // forward
        "आमंत्रित",         // invite
    )

    private val LATIN_WORD_REGEXES: List<Regex> = LATIN_WORD_TERMS.map { term ->
        Regex("""(?<![\p{L}\p{N}])${Regex.escape(term)}(?![\p{L}\p{N}])""", RegexOption.IGNORE_CASE)
    }

    /** High-risk / sensitive package deny list matching backend safety/policy.py. */
    val SENSITIVE_PACKAGES: Set<String> = setOf(
        "com.phonepe.app",
        "net.one97.paytm",
        "in.org.npci.upiapp",
        "com.google.android.apps.nbu.paisa.user",
        "com.amazon.mShop.android.shopping",
    )

    /** Screen/element markers that indicate payments, banking, OTP, passwords, or two-step PIN. */
    val SENSITIVE_SCREEN_KEYWORDS: Set<String> = setOf(
        "upi pin",
        "enter pin",
        "one time password",
        "otp",
        "cvv",
        "bank account",
        "confirm payment",
        "send money",
        "two-step verification",
        "passcode",
        "password",
        "கடவுச்சொல்",
        "पासवर्ड",
        "यूपीआई पिन",
    )

    fun isTerminalControl(className: String?): Boolean {
        val simple = className.orEmpty().lowercase().substringAfterLast('.')
        if (simple.isEmpty()) return false
        return TERMINAL_CLASS_TOKENS.any { tok -> simple == tok || simple.contains(tok) }
    }

    fun matchesBlocklist(vararg candidates: String?): Boolean {
        for (raw in candidates) {
            val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            if (LATIN_WORD_REGEXES.any { it.containsMatchIn(text) }) return true
            val lower = text.lowercase()
            if (INDIC_SUBSTRING_TERMS.any { it in lower }) return true
        }
        return false
    }

    fun classifyNode(className: String?, vararg labels: String?): SkipReason {
        if (isTerminalControl(className)) return SkipReason.TERMINAL_CONTROL
        if (matchesBlocklist(*labels)) return SkipReason.BLOCKLISTED_ACTION
        return SkipReason.SAFE
    }

    fun controlKindForClass(className: String?): String {
        val simple = className.orEmpty().lowercase().substringAfterLast('.')
        return when {
            "switch" in simple -> "switch"
            "checkbox" in simple -> "checkbox"
            "radiobutton" in simple -> "radio"
            "seekbar" in simple -> "seek_bar"
            "edittext" in simple || "autocomplete" in simple -> "edit_text"
            "imagebutton" in simple -> "image_button"
            "button" in simple -> "button"
            else -> "clickable"
        }
    }

    fun isSensitiveScreen(snapshot: RedactedSnapshot): Boolean {
        if (snapshot.isSensitive) return true
        if (snapshot.packageName in SENSITIVE_PACKAGES) return true
        if (snapshot.elements.any { it.role == "password_field" }) return true
        val combined = buildString {
            snapshot.windowClass?.let { append(it).append(' ') }
            for (el in snapshot.elements) {
                el.text?.let { append(it).append(' ') }
                el.contentDesc?.let { append(it).append(' ') }
            }
        }.lowercase()
        return SENSITIVE_SCREEN_KEYWORDS.any { kw -> kw in combined }
    }
}
