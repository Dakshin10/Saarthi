package ai.saarthi.net

import ai.saarthi.memory.MemoryPackStore
import ai.saarthi.net.model.DirectiveDto
import ai.saarthi.net.model.NavGraphSubsetDto
import ai.saarthi.resolve.StepResolver
import ai.saarthi.screen.RedactedSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * BackendClient — the ONLY class that sends data to the Saarthi backend.
 *
 * Invariant G3: only accepts RedactedSnapshot (enforced at compile time).
 */
class BackendClient(
    private val configuredBaseUrl: String? = null,
    private val tokenStore: TokenStore = TokenStore(),
) {
    private val baseUrl: String
        get() = (configuredBaseUrl?.takeIf { it.isNotBlank() } ?: BackendConfig.baseUrl)
            ?.trimEnd('/')
            ?: throw IllegalStateException("Backend base URL not initialized")

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    private var deviceJwt: String? = null

    fun setDeviceJwt(jwt: String) {
        deviceJwt = jwt
    }

    suspend fun registerDevice(
        appVersion: String,
        androidSdk: Int,
        deviceModel: String,
        oemFamily: String? = null,
        osSkin: String? = null,
        osBuild: String? = null,
        locale: String? = null,
    ): String =
        withContext(Dispatchers.IO) {
            val payload = JSONObject().apply {
                put("app_version", appVersion)
                put("android_sdk", androidSdk)
                put("device_model", deviceModel)
                if (!oemFamily.isNullOrBlank()) put("oem_family", oemFamily)
                if (!osSkin.isNullOrBlank()) put("os_skin", osSkin)
                if (!osBuild.isNullOrBlank()) put("os_build", osBuild)
                if (!locale.isNullOrBlank()) put("locale", locale)
            }
            val req = Request.Builder()
                .url("$baseUrl/v1/devices/register")
                .post(payload.toString().toRequestBody(jsonMedia))
                .build()
            client.newCall(req).execute().use { resp ->
                val body = JSONObject(resp.body?.string() ?: "{}")
                val token = body.getString("device_token")
                deviceJwt = token
                token
            }
        }

    suspend fun createSession(
        entryPoint: String = "bubble_mic",
        uiLocale: String? = null,
        oemFamily: String? = null,
        osSkin: String? = null,
        osBuild: String? = null,
    ): String =
        withContext(Dispatchers.IO) {
            val payload = JSONObject().apply {
                put("entry_point", entryPoint)
                if (!uiLocale.isNullOrBlank()) put("ui_locale", uiLocale)
                if (!oemFamily.isNullOrBlank()) put("oem_family", oemFamily)
                if (!osSkin.isNullOrBlank()) put("os_skin", osSkin)
                if (!osBuild.isNullOrBlank()) put("os_build", osBuild)
            }
            val req = authBuilder("$baseUrl/v1/sessions")
                .post(payload.toString().toRequestBody(jsonMedia))
                .build()
            client.newCall(req).execute().use { resp ->
                JSONObject(resp.body?.string() ?: "{}").getString("session_id")
            }
        }

    suspend fun sendEvent(
        sessionId: String,
        eventSeq: Int,
        eventType: String,
        transcript: String? = null,
        snapshot: RedactedSnapshot? = null, // G3: RedactedSnapshot only
        stepId: String? = null,
    ): JSONObject = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("event_seq", eventSeq)
            put("type", eventType)
            if (transcript != null) {
                put("utterance", JSONObject().put("text", transcript))
            }
            if (snapshot != null) {
                put("screen", snapshotToJson(snapshot))
            }
            if (stepId != null) {
                put("task_context", JSONObject().put("current_step_id", stepId))
            }
        }
        val req = authBuilder("$baseUrl/v1/sessions/$sessionId/events")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            JSONObject(resp.body?.string() ?: "{}")
        }
    }

    suspend fun recoverMissingTarget(
        sessionId: String,
        eventSeq: Int,
        snapshot: RedactedSnapshot, // G3: RedactedSnapshot only
        stepId: String? = null,
        expectedPackage: String? = null,
        language: String = "en",
    ): DirectiveDto? = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("event_seq", eventSeq)
            put("screen", snapshotToJson(snapshot))
            if (stepId != null) put("step_id", stepId)
            if (expectedPackage != null) put("expected_package", expectedPackage)
            put("language", language)
        }
        val req = authBuilder("$baseUrl/v1/sessions/$sessionId/recover")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@withContext null
            val body = JSONObject(resp.body?.string() ?: "{}")
            val dir = body.optJSONObject("directive") ?: return@withContext null
            runCatching { DirectiveDto.fromJson(dir) }.getOrNull()
        }
    }

    suspend fun sendSensitiveHalt(
        sessionId: String,
        eventSeq: Int,
        reason: String,
    ): Boolean = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("event_seq", eventSeq)
            put("type", "SENSITIVE")
            put(
                "sensitive",
                JSONObject().apply {
                    put("entered", true)
                    put("reason", reason)
                },
            )
        }
        val req = authBuilder("$baseUrl/v1/sessions/$sessionId/events")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
        runCatching {
            client.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    suspend fun fetchSafetyConfig(): JSONObject? = withContext(Dispatchers.IO) {
        val req = authBuilder("$baseUrl/v1/safety/config").get().build()
        runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                JSONObject(resp.body?.string() ?: "{}")
            }
        }.getOrNull()
    }

    data class CircleAskResult(
        val explanation: String,
        val captionText: String,
        val perceptionMode: String,
    )

    suspend fun circleAsk(
        sessionId: String,
        snapshot: RedactedSnapshot, // G3: RedactedSnapshot only
        selectedText: String,
        surroundingContext: String,
        perceptionMode: String,
        targetElementId: String?,
        language: String = "en",
        imageBase64: String? = null,
    ): CircleAskResult? = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("screen", snapshotToJson(snapshot))
            put("selected_text", selectedText)
            put("surrounding_context", surroundingContext)
            put("perception_mode", perceptionMode)
            if (targetElementId != null) put("target_element_id", targetElementId)
            put("language", language)
            if (!imageBase64.isNullOrBlank()) put("image_base64", imageBase64)
        }
        val req = authBuilder("$baseUrl/v1/sessions/$sessionId/circle-ask")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
        runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = JSONObject(resp.body?.string() ?: "{}")
                val exp = body.optString("explanation", "").trim()
                if (exp.isEmpty()) return@use null
                CircleAskResult(
                    explanation = exp,
                    captionText = body.optString("caption_text", exp).ifBlank { exp },
                    perceptionMode = body.optString("perception_mode", perceptionMode),
                )
            }
        }.getOrNull()
    }

    suspend fun endSession(sessionId: String) = withContext(Dispatchers.IO) {
        val req = authBuilder("$baseUrl/v1/sessions/$sessionId/end")
            .post("{}".toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().close()
    }

    private fun authBuilder(url: String): Request.Builder {
        val b = Request.Builder().url(url)
        deviceJwt?.let { b.addHeader("Authorization", "Bearer $it") }
        return b
    }

    private fun snapshotToJson(s: RedactedSnapshot): JSONObject = JSONObject().apply {
        val shortlist = StepResolver.shortlistForLiveAgent(s.elements)
        put("snapshot_id", s.snapshotId)
        put("package", s.packageName)
        put("window_class", s.windowClass ?: JSONObject.NULL)
        put("screen_signature", s.signature)
        put("keyboard_visible", s.imeVisible)
        put("sensitive", s.isSensitive)
        put("truncated", s.truncated || shortlist.elements.size < s.elements.size)
        put("can_scroll_down", shortlist.canScrollDown)
        val arr = JSONArray()
        for (el in shortlist.elements) {
            arr.put(
                JSONObject().apply {
                    put("id", el.id)
                    put("role", el.role)
                    put("text", el.text ?: JSONObject.NULL)
                    put("desc", el.contentDesc ?: JSONObject.NULL)
                    put("view_id", el.viewId ?: JSONObject.NULL)
                    put("clickable", el.clickable)
                    put("scrollable", el.scrollable)
                    put("visible", el.visible)
                    put("region", el.region)
                    put("bounds_norm", JSONArray(el.boundsNorm.map { it.toDouble() }))
                }
            )
        }
        put("elements", arr)
    }

    /**
     * Sync an offline Memory Pack for [packageName] via GET /v1/nav/packs with ETag/304.
     */
    suspend fun syncMemoryPack(
        packsDir: File,
        packageName: String,
        isWifi: Boolean = true,
    ): Boolean = withContext(Dispatchers.IO) {
        syncMemoryPackBlocking(packsDir, packageName, isWifi)
    }

    fun syncMemoryPackBlocking(
        packsDir: File,
        packageName: String,
        isWifi: Boolean = true,
    ): Boolean {
        val store = MemoryPackStore(packsDir)
        if (!store.shouldSyncToday(packageName, isWifi = isWifi)) {
            return true
        }
        val encodedPkg = java.net.URLEncoder.encode(packageName, "UTF-8")
        val reqBuilder = authBuilder("$baseUrl/v1/nav/packs?package=$encodedPkg")
        store.getEtag(packageName)?.let { reqBuilder.addHeader("If-None-Match", it) }
        val resp = runCatching { client.newCall(reqBuilder.get().build()).execute() }.getOrNull()
            ?: return false
        resp.use {
            if (it.code == 304) {
                store.markSynced(packageName)
                return true
            }
            if (!it.isSuccessful) return false
            val raw = it.body?.string() ?: return false
            val etag = it.header("ETag")
            return store.savePack(packageName, raw, etag)
        }
    }

    /** Device-authenticated nav graph subset for local rerouting (`GET /v1/sessions/{id}/nav-graph`). */
    suspend fun fetchNavGraphSubset(
        sessionId: String,
        packageName: String,
        oem: String? = null,
        systemLang: String? = null,
    ): NavGraphSubsetDto? = withContext(Dispatchers.IO) {
        val encodedSession = java.net.URLEncoder.encode(sessionId, "UTF-8")
        val encodedPkg = java.net.URLEncoder.encode(packageName, "UTF-8")
        val sb = StringBuilder("$baseUrl/v1/sessions/$encodedSession/nav-graph?package=$encodedPkg")
        if (!oem.isNullOrBlank()) {
            sb.append("&oem=").append(java.net.URLEncoder.encode(oem, "UTF-8"))
        }
        if (!systemLang.isNullOrBlank()) {
            sb.append("&system_lang=").append(java.net.URLEncoder.encode(systemLang, "UTF-8"))
        }
        val req = authBuilder(sb.toString()).get().build()
        runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val raw = resp.body?.string() ?: return@use null
                NavGraphSubsetDto.fromJson(JSONObject(raw))
            }
        }.getOrNull()
    }

    /** Zero-PII step divergence report for self-healing recipes (`POST /v1/sessions/{id}/divergence`). */
    suspend fun reportDivergence(
        sessionId: String,
        appPackage: String,
        stepId: String,
        divergedAtStep: Int,
        nextStepId: String? = null,
        screenSignature: String? = null,
        oem: String = "generic",
    ): Boolean = withContext(Dispatchers.IO) {
        val encodedSession = java.net.URLEncoder.encode(sessionId, "UTF-8")
        val payload = JSONObject().apply {
            put("app_package", appPackage)
            put("step_id", stepId)
            put("diverged_at_step", divergedAtStep.coerceAtLeast(0))
            if (!nextStepId.isNullOrBlank()) put("next_step_id", nextStepId)
            if (!screenSignature.isNullOrBlank()) put("screen_signature", screenSignature)
            put("oem", oem.ifBlank { "generic" })
        }
        val req = authBuilder("$baseUrl/v1/sessions/$encodedSession/divergence")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
        runCatching {
            client.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }
}
