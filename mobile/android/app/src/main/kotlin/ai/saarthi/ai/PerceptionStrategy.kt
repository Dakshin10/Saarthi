package ai.saarthi.ai

import ai.saarthi.circle.SelectionResolver

/**
 * 3-tier perception escalation: keeps pixels on-device whenever the accessibility
 * tree already explains the selection, escalating to HYBRID or VISION_ONLY only when needed.
 */
object PerceptionStrategy {

    const val TRUSTED_CONFIDENCE = 55

    enum class Mode {
        ACCESSIBILITY_ONLY,
        HYBRID,
        VISION_ONLY,
    }

    data class Decision(
        val mode: Mode,
        val reason: String,
    ) {
        val needsPixels: Boolean get() = mode != Mode.ACCESSIBILITY_ONLY
    }

    fun decide(target: SelectionResolver.SelectedTarget): Decision {
        val element = target.element
        val label = element?.text?.trim().orEmpty().ifEmpty { element?.contentDesc?.trim().orEmpty() }

        if (element != null &&
            label.isNotBlank() &&
            target.confidence >= TRUSTED_CONFIDENCE &&
            !target.ambiguous
        ) {
            return Decision(
                Mode.ACCESSIBILITY_ONLY,
                "resolved \"$label\" at confidence ${target.confidence}",
            )
        }

        if (element != null) {
            val why = if (target.ambiguous) "ambiguous match" else "low confidence ${target.confidence}"
            return Decision(Mode.HYBRID, "$why — pixels + tree context disambiguate")
        }

        if (target.selectedText.isNotBlank()) {
            return Decision(
                Mode.ACCESSIBILITY_ONLY,
                "readable text (${target.selectedText.length} chars) without single control",
            )
        }

        return Decision(Mode.VISION_ONLY, "no accessibility semantics in selected region")
    }

    fun isSatisfiable(decision: Decision, visionAvailable: Boolean): Boolean = when (decision.mode) {
        Mode.ACCESSIBILITY_ONLY -> true
        Mode.HYBRID -> true
        Mode.VISION_ONLY -> visionAvailable
    }
}
