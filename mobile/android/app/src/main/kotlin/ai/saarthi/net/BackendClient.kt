package ai.saarthi.net

import ai.saarthi.net.model.DirectiveDto
import ai.saarthi.screen.RedactedSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * BackendClient — the ONLY class that sends data to the Saarthi backend.
 *
 * Invariant G3: only accepts RedactedSnapshot (enforced at compile time).
 */
class BackendClient(
    private val baseUrl: String,
    private val tokenStore: TokenStore,
) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    private var deviceJwt: String? = null

    fun setDeviceJwt(jwt: String) {
        deviceJwt = jwt
    }

    suspend fun registerDevice(appVersion: String, androidSdk: Int, deviceModel: String): String =
        withContext(Dispatchers.IO) {
            val payload = JSONObject().apply {
                put("app_version", appVersion)
                put("android_sdk", androidSdk)
                put("device_model", deviceModel)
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

    suspend fun createSession(entryPoint: String = "bubble_mic"): String =
        withContext(Dispatchers.IO) {
            val payload = JSONObject().put("entry_point", entryPoint)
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
        sttProvider: String? = null,
    ): JSONObject = withContext(Dispatchers.IO) {
        val payload = buildEventPayload(eventSeq, eventType, transcript, snapshot, stepId, sttProvider)
        val req = authBuilder("$baseUrl/v1/sessions/$sessionId/events")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            JSONObject(resp.body?.string() ?: "{}")
        }
    }

    internal fun buildEventPayload(
        eventSeq: Int,
        eventType: String,
        transcript: String? = null,
        snapshot: RedactedSnapshot? = null,
        stepId: String? = null,
        sttProvider: String? = null,
    ): JSONObject = JSONObject().apply {
        put("event_seq", eventSeq)
        if (snapshot != null && snapshot.isSensitive) {
            put("type", "SENSITIVE")
            put(
                "sensitive",
                JSONObject().apply {
                    put("entered", true)
                    put("reason", "on_device_redactor")
                    put("package", snapshot.packageName)
                },
            )
            put("screen", snapshotToJson(snapshot))
        } else {
            put("type", eventType)
            if (transcript != null) {
                put(
                    "utterance",
                    JSONObject().apply {
                        put("text", transcript)
                        if (!sttProvider.isNullOrBlank()) put("stt_provider", sttProvider)
                    },
                )
            }
            if (snapshot != null) {
                put("screen", snapshotToJson(snapshot))
            }
        }
        if (stepId != null) {
            put("task_context", JSONObject().put("current_step_id", stepId))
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
        if (snapshot.isSensitive) return@withContext null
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

    suspend fun endSession(sessionId: String) = withContext(Dispatchers.IO) {
        val req = authBuilder("$baseUrl/v1/sessions/$sessionId/end")
            .post("{}".toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().close()
    }

    data class VoiceTokenResult(
        val token: String,
        val wsUrl: String,
        val expiresAtMs: Long,
    )

    suspend fun mintVoiceToken(): VoiceTokenResult? = withContext(Dispatchers.IO) {
        val req = authBuilder("$baseUrl/v1/voice/token")
            .post("{}".toRequestBody(jsonMedia))
            .build()
        runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                parseVoiceTokenResponse(resp.body?.string() ?: "{}")
            }
        }.getOrNull()
    }

    internal fun parseVoiceTokenResponse(
        rawJson: String,
        nowMs: Long = System.currentTimeMillis(),
    ): VoiceTokenResult? {
        val body = JSONObject(rawJson)
        val token = body.optString("token", "").takeIf { it.isNotBlank() } ?: return null
        val wsUrl = body.optString("ws_url", "").takeIf { it.isNotBlank() }
            ?: "wss://platform-api.wisprflow.ai/api/v1/dash/client_ws"
        val expiresAtStr = body.optString("expires_at", "").takeIf { it.isNotBlank() }
        val expiresAtMs = if (expiresAtStr != null) {
            runCatching { java.time.Instant.parse(expiresAtStr).toEpochMilli() }.getOrNull()
        } else {
            null
        } ?: (nowMs + body.optLong("expires_in_sec", 300L) * 1000L)
        return VoiceTokenResult(token = token, wsUrl = wsUrl, expiresAtMs = expiresAtMs)
    }

    private fun authBuilder(url: String): Request.Builder {
        val b = Request.Builder().url(url)
        deviceJwt?.let { b.addHeader("Authorization", "Bearer $it") }
        return b
    }

    internal fun snapshotToJson(s: RedactedSnapshot): JSONObject = JSONObject().apply {
        put("snapshot_id", s.snapshotId)
        put("package", s.packageName)
        put("window_class", s.windowClass ?: JSONObject.NULL)
        put("screen_signature", s.signature)
        put("keyboard_visible", s.imeVisible)
        put("sensitive", s.isSensitive)
        put("truncated", s.truncated)
        val arr = JSONArray()
        if (!s.isSensitive) {
            for (el in s.elements) {
                arr.put(
                    JSONObject().apply {
                        put("id", el.id)
                        put("role", el.role)
                        put("text", el.text ?: JSONObject.NULL)
                        put("desc", el.contentDesc ?: JSONObject.NULL)
                        put("view_id", el.viewId ?: JSONObject.NULL)
                        put("clickable", el.clickable)
                        put("visible", el.visible)
                        put("region", el.region)
                        put("bounds_norm", JSONArray(el.boundsNorm.map { it.toDouble() }))
                    }
                )
            }
        }
        put("elements", arr)
    }
}
