package ai.saarthi.safety

import ai.saarthi.screen.ScreenNormalizer
import android.text.InputType

/**
 * Local-only sensitive-screen detector (never waits on the network).
 *
 * Phase 0 finding: Android AccessibilityService cannot read another window's FLAG_SECURE
 * via AccessibilityWindowInfo/AccessibilityNodeInfo; secure-window detection relies on
 * AccessibilityService.takeScreenshot() failure (ERROR_TAKE_SCREENSHOT_SECURE_WINDOW) in Phase 11.
 */
object SensitiveScreenDetector {

    data class DetectionResult(
        val isSensitive: Boolean,
        val reason: String? = null,
    )

    private val PASSWORD_INPUT_VARIATIONS = setOf(
        InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
    )

    fun isPasswordInputType(role: String, inputType: Int): Boolean {
        if (inputType == 0) return false
        val masked = inputType and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)
        if (masked in PASSWORD_INPUT_VARIATIONS) return true
        // Numeric password variation bit (0x10) on TYPE_CLASS_NUMBER (0x02)
        val isNumericPwd = (inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_NUMBER &&
            (inputType and InputType.TYPE_MASK_VARIATION) == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        return role == "edit_text" && isNumericPwd
    }

    fun hasSensitiveKeyword(text: String, keywords: Set<String> = SafetyConfigCache.sensitiveKeywords): Boolean {
        if (text.isBlank()) return false
        val lower = text.lowercase()
        return keywords.any { kw ->
            val k = kw.lowercase()
            if (k.all { it.isLetter() && it.code < 128 }) {
                Regex("""\b${Regex.escape(k)}\b""").containsMatchIn(lower)
            } else {
                k in lower
            }
        }
    }

    fun evaluate(
        packageName: String,
        nodes: List<ScreenNormalizer.RawNode>,
        denyPackages: Set<String> = SafetyConfigCache.sensitivePackages,
        keywords: Set<String> = SafetyConfigCache.sensitiveKeywords,
    ): DetectionResult {
        if (packageName in denyPackages) {
            return DetectionResult(true, "deny_package")
        }
        for (node in nodes) {
            if (node.isPassword) {
                return DetectionResult(true, "password_field")
            }
            if (isPasswordInputType(node.role, node.inputType)) {
                return DetectionResult(true, "numeric_password_input")
            }
            val combined = "${node.text.orEmpty()} ${node.desc.orEmpty()}"
            if (hasSensitiveKeyword(combined, keywords)) {
                return DetectionResult(true, "sensitive_keyword")
            }
        }
        return DetectionResult(false, null)
    }

    fun localizedHaltSpeech(language: String): String = when (language.lowercase()) {
        "ta", "ta_mixed" -> "Idhu sensitive screen. Neenga dhaan details enter pannunga."
        "hi" -> "यह संवेदनशील स्क्रीन है। कृपया अपनी जानकारी खुद दर्ज करें।"
        else -> "This is a sensitive screen. Please enter your details yourself."
    }

    fun localizedHaltCaption(language: String): String = when (language.lowercase()) {
        "ta", "ta_mixed" -> "நீங்களே விவரங்களை உள்ளிடவும்."
        "hi" -> "कृपया अपनी जानकारी खुद दर्ज करें।"
        else -> "Please enter your details yourself."
    }
}
