/*
 * Portions adapted from ScreenSaathi (PerceptionStrategy.kt).
 *
 * MIT License
 *
 * Copyright (c) 2026 Nitish R.G.
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
package ai.saarthi.screen

/**
 * Accessibility-first, privacy-gated perception policy (adapted from ScreenSaathi PerceptionStrategy).
 *
 * Sensitive screens are hard-blocked (SENSITIVE_BLOCKED) so pixels never leave the device.
 */
object PerceptionStrategy {

    const val TRUSTED_CONFIDENCE = 55

    enum class Mode {
        ACCESSIBILITY_ONLY,
        HYBRID,
        VISION_ONLY,
        SENSITIVE_BLOCKED,
    }

    data class Decision(
        val mode: Mode,
        val reason: String,
    ) {
        val needsPixels: Boolean
            get() = mode == Mode.HYBRID || mode == Mode.VISION_ONLY
    }

    fun decide(
        snapshot: RedactedSnapshot,
        element: RedactedElement?,
        confidence: Int,
        ambiguous: Boolean,
        selectedText: String = "",
        allowMessagingOtpContext: Boolean = false,
        hasPasswordField: Boolean = false,
    ): Decision {
        if (ScreenNormalizer.isDenyListedPackage(snapshot.packageName) || hasPasswordField) {
            return Decision(
                Mode.SENSITIVE_BLOCKED,
                "banking/UPI package or password field — blocked",
            )
        }
        if (snapshot.isSensitive && !allowMessagingOtpContext) {
            return Decision(
                Mode.SENSITIVE_BLOCKED,
                "sensitive screen — pixels and element details blocked",
            )
        }

        val label = element?.text ?: element?.contentDesc
        if (element != null && !label.isNullOrBlank() && confidence >= TRUSTED_CONFIDENCE && !ambiguous) {
            return Decision(
                Mode.ACCESSIBILITY_ONLY,
                "resolved \"${label.trim()}\" at confidence $confidence",
            )
        }

        if (element != null) {
            val why = if (ambiguous) "ambiguous match" else "low confidence $confidence"
            return Decision(Mode.HYBRID, "$why — pixels may disambiguate")
        }

        if (selectedText.isNotBlank()) {
            return Decision(
                Mode.ACCESSIBILITY_ONLY,
                "no single control, but ${selectedText.length} chars of text were readable",
            )
        }

        return Decision(
            Mode.VISION_ONLY,
            "no accessibility semantics in the selected region",
        )
    }

    fun isSatisfiable(decision: Decision, visionAvailable: Boolean): Boolean =
        when (decision.mode) {
            Mode.SENSITIVE_BLOCKED -> false
            Mode.ACCESSIBILITY_ONLY -> true
            Mode.HYBRID -> true
            Mode.VISION_ONLY -> visionAvailable
        }
}
