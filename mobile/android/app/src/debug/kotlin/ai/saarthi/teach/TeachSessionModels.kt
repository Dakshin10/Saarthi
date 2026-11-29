package ai.saarthi.teach

import org.json.JSONArray
import org.json.JSONObject

data class TeachStepRecord(
    val index: Int,
    val stepType: String,
    val beforeSignature: String,
    val afterSignature: String,
    val viewId: String?,
    val contentDesc: String?,
    val text: String?,
    val className: String?,
    val region: String?,
    val boundsNorm: List<Float>,
    val postconditionLabels: List<String>,
    val postconditionPackage: String?,
    val localeIndependent: Boolean,
    val timestampMs: Long,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("index", index)
        put("step_type", stepType)
        put("before_signature", beforeSignature)
        put("after_signature", afterSignature)
        put("view_id", viewId ?: JSONObject.NULL)
        put("content_desc", contentDesc ?: JSONObject.NULL)
        put("text", text ?: JSONObject.NULL)
        put("class_name", className ?: JSONObject.NULL)
        put("region", region ?: JSONObject.NULL)
        put("bounds_norm", JSONArray(boundsNorm))
        put("postcondition_labels", JSONArray(postconditionLabels))
        put("postcondition_package", postconditionPackage ?: JSONObject.NULL)
        put("locale_independent", localeIndependent)
        put("timestamp_ms", timestampMs)
    }
}

data class TeachRecordingPayload(
    val seedTaskId: String?,
    val packageName: String,
    val appVersionCode: Long,
    val oemFamily: String,
    val osSkin: String,
    val osBuild: String,
    val uiLocale: String,
    val steps: List<TeachStepRecord>,
    val doneWhenLabels: List<String>,
    val completed: Boolean,
    val abortedReason: String? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("seed_task_id", seedTaskId ?: JSONObject.NULL)
        put("package", packageName)
        put("app_version_code", appVersionCode)
        put("oem_family", oemFamily)
        put("os_skin", osSkin)
        put("os_build", osBuild)
        put("ui_locale", uiLocale)
        put("steps", JSONArray(steps.map { it.toJson() }))
        put("done_when_labels", JSONArray(doneWhenLabels))
        put("completed", completed)
        put("aborted_reason", abortedReason ?: JSONObject.NULL)
    }
}
