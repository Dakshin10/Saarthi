package ai.saarthi.resolve

import ai.saarthi.net.model.NodeMatcherDto
import ai.saarthi.net.model.ScreenSpecDto
import ai.saarthi.net.model.StepAction
import ai.saarthi.net.model.StepTimeoutsDto
import ai.saarthi.net.model.TargetSpecDto
import ai.saarthi.net.model.WindowKind
import ai.saarthi.net.model.optStringOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * Backward-compatible v1/v2 step & plan parser on Android.
 * Accepts both legacy v1 step JSON (camelCase keys from the Flutter bridge) and
 * v2 GuidancePlan/StepSpec JSON (snake_case keys from recipes and the backend).
 */
object RecipeAdapter {

    private const val DEFAULT_CAPTION = "Next step"

    data class ParsedStep(
        val stepId: String?,
        val caption: String,
        val speechText: String,
        val instructions: Map<String, String>,
        val targetSpec: TargetSpecDto,
        val pre: ScreenSpecDto?,
        val action: StepAction,
        val expectedAfter: PostconditionEvaluator.Postcondition?,
        val expectedDialogs: List<ScreenSpecDto>,
        val timeouts: StepTimeoutsDto?,
        val optional: Boolean,
        /** Package the user should be in for this step (pre-screen package). */
        val expectedPackage: String?,
        /**
         * Package whose arrival in the foreground *completes* this step. Only set for open-app
         * steps (explicit `expectedPackage`, or `assist.type == OPEN_APP`). Must stay null for
         * ordinary in-app steps, or the navigator would treat every step as already done.
         */
        val completionPackage: String?,
        val disabledHint: Map<String, String>,
        val loadingMarkers: List<NodeMatcherDto>,
        val post: PostSpec? = null,
    )

    fun parseStepsJson(stepsJson: String, defaultPackage: String? = null): List<ParsedStep> {
        val arr = runCatching { JSONArray(stepsJson) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val obj = arr.optJSONObject(i) ?: return@mapNotNull null
            runCatching { parseStepObject(obj, defaultPackage) }.getOrNull()
        }
    }

    fun parseStepObject(obj: JSONObject, defaultPackage: String? = null): ParsedStep {
        val cap = obj.optStringOrNull("caption") ?: obj.optStringOrNull("caption_text") ?: DEFAULT_CAPTION
        val speech = obj.optStringOrNull("speechText") ?: obj.optStringOrNull("speech_text") ?: cap

        val targetObj = obj.optJSONObject("target_spec") ?: obj.optJSONObject("target")
        val rawTarget = if (targetObj != null) {
            TargetSpecDto.fromJson(targetObj)
        } else {
            TargetSpecDto(
                labels = jsonList(obj.optJSONArray("labels")),
                viewIdHints = jsonList(obj.optJSONArray("viewIdHints")),
                roles = jsonList(obj.optJSONArray("roles")),
                regionHint = obj.optStringOrNull("regionHint"),
                packageName = obj.optStringOrNull("expectedPackage") ?: defaultPackage,
            )
        }
        val targetSpec = rawTarget.copy(labels = LabelVariants.expand(rawTarget.labels))

        val completionPkg = obj.optStringOrNull("expectedPackage") ?: openAppAssistPackage(obj)
        val expectedPkg = completionPkg ?: targetSpec.packageName ?: defaultPackage

        val pre = ScreenSpecDto.fromJson(obj.optJSONObject("pre"))
            ?: if (expectedPkg != null || targetSpec.labels.isNotEmpty()) {
                ScreenSpecDto(packageName = expectedPkg, windowKind = WindowKind.ANY)
            } else {
                null
            }

        val postObj = obj.optJSONObject("expectedAfter") ?: obj.optJSONObject("expected_after") ?: obj.optJSONObject("post")

        return ParsedStep(
            stepId = obj.optStringOrNull("stepId") ?: obj.optStringOrNull("step_id"),
            caption = cap,
            speechText = speech,
            instructions = stringMap(obj.optJSONObject("instructions") ?: obj.optJSONObject("instructions_by_lang")),
            targetSpec = targetSpec,
            pre = pre,
            action = StepAction.fromString(obj.optStringOrNull("action")),
            expectedAfter = PostconditionEvaluator.fromJson(postObj),
            expectedDialogs = screenSpecs(obj.optJSONArray("expected_dialogs") ?: obj.optJSONArray("expectedDialogs")),
            timeouts = StepTimeoutsDto.fromJson(obj.optJSONObject("timeouts")),
            optional = obj.optBoolean("optional", false),
            expectedPackage = expectedPkg,
            completionPackage = completionPkg,
            disabledHint = stringMap(obj.optJSONObject("disabled_hint")),
            loadingMarkers = nodeMatchers(obj.optJSONArray("loading_markers")),
            post = PostSpec.fromJson(postObj),
        )
    }

    /**
     * Maps a parsed step onto the navigator's step model. Speech uses the authored
     * per-language instruction when one exists for [language], else the plan's speech text.
     */
    fun toNavigatorStep(step: ParsedStep, language: String): GuidanceStepNavigator.StepSpec =
        GuidanceStepNavigator.StepSpec(
            stepId = step.stepId,
            caption = step.caption,
            speechText = step.instructions[language]?.takeIf { it.isNotBlank() } ?: step.speechText,
            labels = step.targetSpec.labels,
            viewIdHints = step.targetSpec.viewIdHints,
            roles = step.targetSpec.roles,
            regionHint = step.targetSpec.regionHint,
            expectedPackage = step.completionPackage,
            expectedAfter = step.expectedAfter,
            target = step.targetSpec,
            pre = step.pre,
            action = step.action,
            expectedDialogs = step.expectedDialogs,
            timeouts = step.timeouts,
            optional = step.optional,
            instructions = step.instructions,
            disabledHint = step.disabledHint,
            loadingMarkers = step.loadingMarkers,
            post = step.post,
        )

    fun parseNavigatorSteps(stepsJson: String, language: String, defaultPackage: String? = null): List<GuidanceStepNavigator.StepSpec> =
        parseStepsJson(stepsJson, defaultPackage).map { toNavigatorStep(it, language) }

    private fun openAppAssistPackage(obj: JSONObject): String? {
        val assist = obj.optJSONObject("assist") ?: return null
        if (!assist.optStringOrNull("type").equals("OPEN_APP", ignoreCase = true)) return null
        return assist.optStringOrNull("package")
    }

    private fun stringMap(obj: JSONObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        val out = LinkedHashMap<String, String>()
        obj.keys().forEach { k -> obj.optStringOrNull(k)?.trim()?.takeIf { it.isNotEmpty() }?.let { out[k] = it } }
        return out
    }

    private fun screenSpecs(arr: JSONArray?): List<ScreenSpecDto> =
        if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { ScreenSpecDto.fromJson(arr.optJSONObject(it)) }

    private fun nodeMatchers(arr: JSONArray?): List<NodeMatcherDto> =
        if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { NodeMatcherDto.fromJson(arr.optJSONObject(it)) }

    private fun jsonList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            if (arr.isNull(i)) null else arr.optString(i, "").takeIf { s -> s.isNotEmpty() }
        }
    }
}
