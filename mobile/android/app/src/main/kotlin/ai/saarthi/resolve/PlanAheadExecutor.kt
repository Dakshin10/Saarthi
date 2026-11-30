package ai.saarthi.resolve

import ai.saarthi.net.model.DirectiveDto
import ai.saarthi.net.model.StreamMessageDto
import ai.saarthi.net.model.TargetSpecDto
import ai.saarthi.screen.RedactedSnapshot

/**
 * Local plan-ahead execution engine (Phase 5).
 *
 * For Layer 1 plans, the phone receives all steps upfront and advances locally
 * using StepResolver + expected_after screen fingerprints/packages without
 * waiting on the server. Server verification runs asynchronously and only
 * intervenes via step_directive when the user goes off-script.
 */
class PlanAheadExecutor(
    private val onBackgroundReportScreen: ((RedactedSnapshot, String) -> Unit)? = null,
    private val onBackgroundReportTap: ((String, String?, RedactedSnapshot) -> Unit)? = null,
    private val onServerIntervention: ((DirectiveDto) -> Unit)? = null,
) {
    data class PlanStep(
        val stepId: String,
        val targetSpec: TargetSpecDto,
        val instructionsByLang: Map<String, String> = emptyMap(),
        val defaultSpeech: String,
        val defaultCaption: String,
        val ttsAudioUrl: String? = null,
        val expectedAfterSignature: String? = null,
        val expectedPackage: String? = null,
    ) {
        fun instructionFor(language: String): String =
            instructionsByLang[language] ?: instructionsByLang["en"] ?: defaultSpeech
    }

    data class ExecutionState(
        val stepIndex: Int,
        val stepTotal: Int,
        val stepId: String,
        val instructionText: String,
        val captionText: String,
        val ttsAudioUrl: String?,
        val resolvedElementId: String?,
        val completed: Boolean = false,
    )

    private var steps: List<PlanStep> = emptyList()
    var currentStepIndex: Int = 0
        private set
    var isCompleted: Boolean = false
        private set
    private var lastResolvedElementId: String? = null

    fun loadPlan(planSteps: List<PlanStep>) {
        steps = planSteps
        currentStepIndex = 0
        isCompleted = planSteps.isEmpty()
        lastResolvedElementId = null
    }

    /**
     * Evaluate [snapshot] locally against the loaded plan:
     * - If the current step's expectedAfterSignature or expectedPackage matches,
     *   advances locally to the next step (or completion) immediately without network wait.
     * - Resolves the active step's target via StepResolver and reports screen/tap in background.
     */
    fun onScreenUpdated(snapshot: RedactedSnapshot, language: String = "en"): ExecutionState? {
        if (steps.isEmpty() || isCompleted) return null

        var cur = steps[currentStepIndex]
        val sigMatched = cur.expectedAfterSignature != null &&
            snapshot.signature == cur.expectedAfterSignature
        val pkgMatched = cur.expectedAfterSignature == null &&
            cur.expectedPackage != null &&
            snapshot.packageName == cur.expectedPackage

        if (sigMatched || pkgMatched) {
            onBackgroundReportTap?.invoke(cur.stepId, lastResolvedElementId, snapshot)
            if (currentStepIndex < steps.lastIndex) {
                currentStepIndex++
                cur = steps[currentStepIndex]
            } else {
                isCompleted = true
                onBackgroundReportScreen?.invoke(snapshot, cur.stepId)
                return ExecutionState(
                    stepIndex = steps.size,
                    stepTotal = steps.size,
                    stepId = cur.stepId,
                    instructionText = cur.instructionFor(language),
                    captionText = cur.defaultCaption,
                    ttsAudioUrl = cur.ttsAudioUrl,
                    resolvedElementId = null,
                    completed = true,
                )
            }
        }

        val resolution = StepResolver.resolve(cur.targetSpec, snapshot)
        lastResolvedElementId = resolution.elementId
        onBackgroundReportScreen?.invoke(snapshot, cur.stepId)

        return ExecutionState(
            stepIndex = currentStepIndex + 1,
            stepTotal = steps.size,
            stepId = cur.stepId,
            instructionText = cur.instructionFor(language),
            captionText = cur.defaultCaption,
            ttsAudioUrl = cur.ttsAudioUrl,
            resolvedElementId = resolution.elementId,
            completed = false,
        )
    }

    /** Handle asynchronous server step_directive if the user went off-script. */
    fun onServerStreamMessage(msg: StreamMessageDto) {
        if (msg is StreamMessageDto.StepDirective) {
            onServerIntervention?.invoke(msg.directive)
        }
    }
}
