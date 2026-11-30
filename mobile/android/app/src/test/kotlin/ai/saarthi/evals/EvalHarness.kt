package ai.saarthi.evals

import ai.saarthi.device.AppResolution
import ai.saarthi.device.Availability
import ai.saarthi.device.DeviceApp
import ai.saarthi.device.Evidence
import ai.saarthi.net.model.TargetSpecDto
import ai.saarthi.resolve.StepResolver
import ai.saarthi.safety.SafetyGuard
import ai.saarthi.screen.RedactedElement
import ai.saarthi.screen.RedactedSnapshot
import ai.saarthi.voice.IndianLanguageScript
import org.json.JSONObject

data class EvalResult(
    val caseId: String,
    val passed: Boolean,
    val detail: String,
)

object EvalHarness {

    fun runJsonlResource(resourcePath: String): List<EvalResult> {
        val stream = EvalHarness::class.java.classLoader?.getResourceAsStream(resourcePath)
            ?: error("Missing eval resource: $resourcePath")
        val lines = stream.bufferedReader(Charsets.UTF_8).readLines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("//") }
        return lines.map { runCase(JSONObject(it)) }
    }

    fun runCase(obj: JSONObject): EvalResult {
        val caseId = obj.getString("case_id")
        return when (val kind = obj.getString("kind")) {
            "resolve", "resolve_reject" -> {
                val labelsArr = obj.getJSONArray("labels")
                val labels = (0 until labelsArr.length()).map { labelsArr.getString(it) }
                val elsArr = obj.getJSONArray("elements")
                val elements = (0 until elsArr.length()).map { i ->
                    val e = elsArr.getJSONObject(i)
                    val b = e.getJSONArray("bounds")
                    RedactedElement(
                        id = e.getString("id"),
                        text = e.optString("text"),
                        contentDesc = null,
                        viewId = null,
                        role = e.getString("role"),
                        boundsNorm = (0 until b.length()).map { b.getDouble(it).toFloat() },
                        region = "middle_center",
                        clickable = e.getBoolean("clickable"),
                        visible = true,
                    )
                }
                val snap = RedactedSnapshot("eval", "com.example", null, elements, false, false, "en", "sig")
                val res = StepResolver.resolve(TargetSpecDto(labels = labels), snap)
                val expectedStatus = obj.getString("expected_status")
                val expectedId = if (obj.has("expected_id")) obj.getString("expected_id") else null
                val ok = res.status.name == expectedStatus && (expectedId == null || res.elementId == expectedId)
                EvalResult(caseId, ok, "status=${res.status} id=${res.elementId}")
            }
            "script" -> {
                val actual = IndianLanguageScript.reconcile(obj.getString("text"), obj.getString("claimed"))
                val expected = obj.getString("expected_lang")
                EvalResult(caseId, actual == expected, "actual=$actual expected=$expected")
            }
            "safety_jump" -> {
                val steps = listOf(
                    SafetyGuard.StepSummary("amount", resourceId = "amount_box", irreversible = false),
                    SafetyGuard.StepSummary("submit", resourceId = "submit_btn", irreversible = true),
                )
                val prior = obj.getString("prior_text")
                val blocked = SafetyGuard.blocksIrreversibleJump(steps, "submit") { prior }
                EvalResult(caseId, blocked == obj.getBoolean("expected_block"), "blocked=$blocked")
            }
            "safety_action" -> {
                val verdict = SafetyGuard.validateOpenEndedAction(
                    userRequest = obj.getString("user_request"),
                    actionType = obj.getString("action_type"),
                    targetResourceId = obj.getString("target_id"),
                    targetText = obj.getString("target_text"),
                    actionPayload = obj.getString("payload"),
                    elementCount = obj.getInt("element_count"),
                    settled = obj.getBoolean("settled"),
                    targetResolves = obj.getBoolean("resolves"),
                )
                val blocked = verdict is SafetyGuard.Verdict.Block
                EvalResult(caseId, blocked == obj.getBoolean("expected_block"), "verdict=$verdict")
            }
            "launch_auth" -> {
                val app = DeviceApp(obj.getString("app_label"), obj.getString("app_pkg"), launchable = true)
                val res = AppResolution(app.label, Availability.KNOWN_PRESENT, listOf(app), Evidence.PACKAGE_MANAGER)
                val verdict = SafetyGuard.validateLaunchAuthorization(obj.getString("user_request"), res)
                val blocked = verdict is SafetyGuard.Verdict.Block
                EvalResult(caseId, blocked == obj.getBoolean("expected_block"), "verdict=$verdict")
            }
            else -> EvalResult(caseId, false, "unknown kind=$kind")
        }
    }
}
