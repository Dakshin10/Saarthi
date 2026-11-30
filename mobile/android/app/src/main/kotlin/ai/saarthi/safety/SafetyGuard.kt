package ai.saarthi.safety

import ai.saarthi.device.AppResolution
import ai.saarthi.device.Availability

/**
 * Deterministic safety guards sitting between model/planner proposals and the user:
 * - Blocks jumping ahead to an irreversible step while earlier required fields are blank.
 * - Blocks ungrounded plans when the screen snapshot has no elements or unresolved targets.
 * - Enforces whole-word irreversible action checks and launch/type provenance.
 */
object SafetyGuard {

    data class StepSummary(
        val stepId: String,
        val resourceId: String = "",
        val irreversible: Boolean = false,
        val requiresPriorInput: Boolean = false,
    )

    sealed interface Verdict {
        object Allow : Verdict
        data class Block(val reason: String) : Verdict
    }

    private val IRREVERSIBLE_HINTS = setOf(
        "pay", "send", "submit", "confirm", "delete", "remove", "buy",
        "order", "book", "transfer", "call", "checkout", "purchase", "withdraw",
    )

    private val EXECUTING_ACTIONS = setOf("click", "type_text", "launch_app")

    private fun normalize(s: String): String =
        s.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()

    fun blocksIrreversibleJump(
        steps: List<StepSummary>,
        targetStepId: String,
        textOf: (String) -> String?,
    ): Boolean {
        val targetIndex = steps.indexOfFirst { it.stepId == targetStepId }
        if (targetIndex <= 0) return false
        val target = steps[targetIndex]
        if (!target.irreversible) return false

        return steps.take(targetIndex).any { prior ->
            prior.resourceId.isNotEmpty() && textOf(prior.resourceId).isNullOrBlank()
        }
    }

    fun blocksUngroundedPlan(
        elementCount: Int,
        targetResolves: Boolean,
    ): Boolean = elementCount == 0 || !targetResolves

    fun validateOpenEndedAction(
        userRequest: String,
        actionType: String,
        targetResourceId: String,
        targetText: String,
        actionPayload: String,
        elementCount: Int,
        settled: Boolean,
        targetResolves: Boolean,
    ): Verdict {
        if (actionType !in EXECUTING_ACTIONS) return Verdict.Allow
        val req = normalize(userRequest)

        if (elementCount == 0) return Verdict.Block("no readable elements on screen")
        if (!settled) return Verdict.Block("screen has not settled")

        if (actionType == "click" || actionType == "type_text") {
            if (!targetResolves) {
                return Verdict.Block("target not present on screen (id='$targetResourceId' text='$targetText')")
            }
        }

        if (actionType == "type_text") {
            val payload = actionPayload.trim()
            if (payload.isEmpty()) {
                return Verdict.Block("type_text with an empty payload")
            }
            if (!req.contains(normalize(payload))) {
                return Verdict.Block("typed value '$payload' was not supplied by the user")
            }
        }

        // Whole-word check prevents "call" from matching inside "Recall Settings"
        val targetWords = buildSet {
            addAll(normalize(targetResourceId).split(" ").filter { it.isNotBlank() })
            addAll(normalize(targetText).split(" ").filter { it.isNotBlank() })
            addAll(normalize(actionPayload).split(" ").filter { it.isNotBlank() })
        }
        val requestWords = req.split(" ").filter { it.isNotBlank() }.toSet()
        val hint = IRREVERSIBLE_HINTS.firstOrNull { it in targetWords }
        if (hint != null && hint !in requestWords) {
            return Verdict.Block("irreversible action '$hint' was not explicitly requested")
        }

        return Verdict.Allow
    }

    fun validateLaunch(resolution: AppResolution): Verdict = when {
        resolution.availability == Availability.UNKNOWN_DUE_TO_PACKAGE_VISIBILITY ->
            Verdict.Block("cannot verify \"${resolution.query}\" on this device")
        resolution.availability == Availability.KNOWN_ABSENT_WITHIN_VISIBLE_SET ->
            Verdict.Block("\"${resolution.query}\" is not installed")
        resolution.matches.isEmpty() ->
            Verdict.Block("no installed app matches \"${resolution.query}\"")
        resolution.isAmbiguous ->
            Verdict.Block("several apps match \"${resolution.query}\" — ask which one")
        resolution.single?.enabled == false ->
            Verdict.Block("\"${resolution.query}\" is disabled on this device")
        resolution.single?.launchable == false ->
            Verdict.Block("\"${resolution.query}\" cannot be opened directly")
        else -> Verdict.Allow
    }

    fun validateLaunchAuthorization(
        userRequest: String,
        resolution: AppResolution,
        userSelectedPackage: String? = null,
    ): Verdict {
        val evidence = validateLaunch(resolution)
        if (evidence is Verdict.Block) return evidence

        val resolved = resolution.single ?: return Verdict.Block("no single resolved app to authorise")
        if (!userSelectedPackage.isNullOrBlank() && userSelectedPackage == resolved.packageName) {
            return Verdict.Allow
        }

        val req = " ${normalize(userRequest)} "
        val name = normalize(resolved.label)
        if (name.isEmpty() || !req.contains(" $name ")) {
            return Verdict.Block("user did not name \"${resolved.label}\"")
        }
        return Verdict.Allow
    }
}
