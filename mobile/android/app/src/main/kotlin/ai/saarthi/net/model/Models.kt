// Generated from docs/schemas/*.json by scripts/gen_models.py.
// DO NOT HAND-EDIT.
package ai.saarthi.net.model

import org.json.JSONArray
import org.json.JSONObject

data class ElementDto(
    val id: String,
    val role: String,
    val text: String? = null,
    val desc: String? = null,
    val viewId: String? = null,
    val clickable: Boolean,
    val scrollable: Boolean = false,
    val clickableAncestorId: String? = null,
    val checked: Boolean? = null,
    val visible: Boolean,
    val region: String,
    val boundsNorm: List<Double>,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("role", role)
        put("text", text ?: JSONObject.NULL)
        put("desc", desc ?: JSONObject.NULL)
        put("view_id", viewId ?: JSONObject.NULL)
        put("clickable", clickable)
        put("scrollable", scrollable)
        put("clickable_ancestor_id", clickableAncestorId ?: JSONObject.NULL)
        put("checked", checked ?: JSONObject.NULL)
        put("visible", visible)
        put("region", region)
        put("bounds_norm", JSONArray(boundsNorm))
    }
}

data class ScreenSnapshotDto(
    val snapshotId: String,
    val packageName: String,
    val windowClass: String? = null,
    val activityHint: String? = null,
    val screenSignature: String? = null,
    val uiLocaleGuess: String? = null,
    val keyboardVisible: Boolean = false,
    val sensitive: Boolean = false,
    val truncated: Boolean = false,
    val canScrollDown: Boolean = false,
    val elements: List<ElementDto> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("snapshot_id", snapshotId)
        put("package", packageName)
        put("window_class", windowClass ?: JSONObject.NULL)
        put("activity_hint", activityHint ?: JSONObject.NULL)
        put("screen_signature", screenSignature ?: JSONObject.NULL)
        put("ui_locale_guess", uiLocaleGuess ?: JSONObject.NULL)
        put("keyboard_visible", keyboardVisible)
        put("sensitive", sensitive)
        put("truncated", truncated)
        put("can_scroll_down", canScrollDown)
        put("elements", JSONArray(elements.map { it.toJson() }))
    }
}

data class TargetSpecDto(
    val labels: List<String> = emptyList(),
    val viewIdHints: List<String> = emptyList(),
    val roles: List<String> = emptyList(),
    val regionHint: String? = null,
    val packageName: String? = null,
)

data class AssistSpecDto(
    val type: String = "OPEN_APP",
    val packageName: String,
)

sealed class DirectiveDto {
    abstract val type: String
    abstract val speechText: String
    abstract val captionText: String

    data class Speak(
        override val speechText: String,
        override val captionText: String,
    ) : DirectiveDto() {
        override val type: String = "SPEAK"
    }

    data class ConfirmIntent(
        override val speechText: String,
        override val captionText: String,
        val chips: List<String>,
    ) : DirectiveDto() {
        override val type: String = "CONFIRM_INTENT"
    }

    data class Ask(
        override val speechText: String,
        override val captionText: String,
        val chips: List<String> = emptyList(),
    ) : DirectiveDto() {
        override val type: String = "ASK"
    }

    data class GuideStep(
        val snapshotId: String,
        val stepId: String,
        val stepIndex: Int,
        val stepTotal: Int,
        val targetId: String? = null,
        override val speechText: String,
        override val captionText: String,
        val planVersion: Int = 1,
    ) : DirectiveDto() {
        override val type: String = "GUIDE_STEP"
    }

    data class ScrollHint(
        val direction: String,
        override val speechText: String,
        override val captionText: String,
    ) : DirectiveDto() {
        override val type: String = "SCROLL_HINT"
    }

    data class ProposeAction(
        val actionType: String,
        val packageName: String,
        override val speechText: String,
        override val captionText: String,
    ) : DirectiveDto() {
        override val type: String = "PROPOSE_ACTION"
    }

    data class Hold(
        val reason: String,
        override val speechText: String,
        override val captionText: String,
    ) : DirectiveDto() {
        override val type: String = "HOLD"
    }

    data class Complete(
        override val speechText: String,
        override val captionText: String,
        val followUp: String? = null,
    ) : DirectiveDto() {
        override val type: String = "COMPLETE"
    }

    data class End(
        override val speechText: String,
        override val captionText: String,
        val summary: String = "",
    ) : DirectiveDto() {
        override val type: String = "END"
    }

    companion object {
        fun fromJson(obj: JSONObject): DirectiveDto {
            val type = obj.getString("type")
            val speech = obj.getString("speech_text")
            val caption = obj.getString("caption_text")
            return when (type) {
                "SPEAK" -> Speak(speech, caption)
                "CONFIRM_INTENT" -> ConfirmIntent(
                    speech, caption, jsonList(obj.getJSONArray("chips"))
                )
                "ASK" -> Ask(
                    speech, caption,
                    if (obj.has("chips") && !obj.isNull("chips")) jsonList(obj.getJSONArray("chips")) else emptyList()
                )
                "GUIDE_STEP" -> GuideStep(
                    snapshotId = obj.getString("snapshot_id"),
                    stepId = obj.getString("step_id"),
                    stepIndex = obj.getInt("step_index"),
                    stepTotal = obj.getInt("step_total"),
                    targetId = if (obj.isNull("target_id")) null else obj.optString("target_id", ""),
                    speechText = speech,
                    captionText = caption,
                    planVersion = obj.optInt("plan_version", 1),
                )
                "SCROLL_HINT" -> ScrollHint(obj.getString("direction"), speech, caption)
                "PROPOSE_ACTION" -> ProposeAction(
                    obj.getString("action_type"), obj.getString("package"), speech, caption
                )
                "HOLD" -> Hold(obj.getString("reason"), speech, caption)
                "COMPLETE" -> Complete(
                    speech, caption,
                    if (obj.isNull("follow_up")) null else obj.optString("follow_up", "")
                )
                "END" -> End(speech, caption, obj.optString("summary", ""))
                else -> throw IllegalArgumentException("Unknown directive type: $type")
            }
        }

        private fun jsonList(arr: JSONArray): List<String> =
            (0 until arr.length()).map { arr.getString(it) }
    }
}

data class PreferencesDto(
    val language: String = "ta_mixed",
    val captionScript: String = "tamil",
    val speechRate: Double = 0.85,
    val guidanceMode: String = "step_by_step",
    val echoEnabled: Boolean = true,
    val visualFallback: Boolean = false,
    val shareContactNames: Boolean = false,
    val consentTrace: Boolean = false,
)

data class VoiceLimitsDto(
    val maxUtteranceS: Int,
    val remainingDailyS: Int,
)

data class VoiceTokenDto(
    val provider: String = "wispr",
    val wsUrl: String,
    val token: String,
    val expiresAt: String,
    val languages: List<String>,
    val limits: VoiceLimitsDto,
)

data class ErrorDetailDto(
    val code: String,
    val message: String,
    val retryable: Boolean,
)

data class NavAppDto(
    val packageName: String,
    val displayName: String,
    val versionRange: String = "*",
    val oem: String = "generic",
    val systemLang: String = "en",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("package", packageName)
        put("display_name", displayName)
        put("version_range", versionRange)
        put("oem", oem)
        put("system_lang", systemLang)
    }
}

data class LocalizedTextDto(
    val en: String? = null,
    val ta: String? = null,
    val hi: String? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("en", en ?: JSONObject.NULL)
        put("ta", ta ?: JSONObject.NULL)
        put("hi", hi ?: JSONObject.NULL)
    }
}

data class SelectorFallbackDto(
    val kind: String,
    val value: String? = null,
    val text: LocalizedTextDto? = null,
    val index: Int? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("kind", kind)
        put("value", value ?: JSONObject.NULL)
        put("text", text?.toJson() ?: JSONObject.NULL)
        put("index", index ?: JSONObject.NULL)
    }
}

data class NavElementDto(
    val resourceId: String? = null,
    val text: LocalizedTextDto = LocalizedTextDto(),
    val contentDesc: String? = null,
    val className: String? = null,
    val regionHint: String? = null,
    val indexAmongSiblings: Int? = null,
    val controlKind: String? = null,
    val isTerminal: Boolean = false,
    val structuralOnly: Boolean = false,
    val selectors: List<SelectorFallbackDto> = emptyList(),
) {
    fun orderedSelectors(): List<SelectorFallbackDto> {
        if (selectors.isNotEmpty()) return selectors
        return buildList {
            if (!resourceId.isNullOrBlank()) {
                add(SelectorFallbackDto(kind = "resource_id", value = resourceId))
            }
            if (!text.en.isNullOrBlank() || !text.ta.isNullOrBlank() || !text.hi.isNullOrBlank()) {
                add(SelectorFallbackDto(kind = "text", value = text.en ?: text.ta ?: text.hi, text = text))
            }
            if (!contentDesc.isNullOrBlank()) {
                add(SelectorFallbackDto(kind = "content_desc", value = contentDesc))
            }
            if (!className.isNullOrBlank()) {
                add(SelectorFallbackDto(kind = "class_name", value = className))
            }
            if (!regionHint.isNullOrBlank()) {
                add(SelectorFallbackDto(kind = "region_hint", value = regionHint))
            }
            if (indexAmongSiblings != null) {
                add(SelectorFallbackDto(kind = "index_among_siblings", index = indexAmongSiblings))
            }
        }
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("resource_id", resourceId ?: JSONObject.NULL)
        put("text", text.toJson())
        put("content_desc", contentDesc ?: JSONObject.NULL)
        put("class_name", className ?: JSONObject.NULL)
        put("region_hint", regionHint ?: JSONObject.NULL)
        put("index_among_siblings", indexAmongSiblings ?: JSONObject.NULL)
        put("control_kind", controlKind ?: JSONObject.NULL)
        put("is_terminal", isTerminal)
        put("structural_only", structuralOnly)
        put("selectors", JSONArray(orderedSelectors().map { it.toJson() }))
    }
}

typealias TargetSelectorDto = NavElementDto

data class NavScreenDto(
    val signature: String,
    val app: NavAppDto,
    val breadcrumb: String? = null,
    val windowClass: String? = null,
    val isSensitive: Boolean = false,
    val firstSeen: String? = null,
    val lastVerified: String? = null,
    val source: String = "crawl",
    val elements: List<NavElementDto> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("signature", signature)
        put("app", app.toJson())
        put("breadcrumb", breadcrumb ?: JSONObject.NULL)
        put("window_class", windowClass ?: JSONObject.NULL)
        put("is_sensitive", isSensitive)
        put("first_seen", firstSeen ?: JSONObject.NULL)
        put("last_verified", lastVerified ?: JSONObject.NULL)
        put("source", source)
        put("elements", JSONArray(elements.map { it.toJson() }))
    }
}

data class NavEdgeDto(
    val app: NavAppDto,
    val fromSignature: String,
    val toSignature: String,
    val target: NavElementDto,
    val action: String = "click",
    val source: String = "crawl",
    val verifiedCount: Int = 1,
    val failCount: Int = 0,
    val lastVerified: String? = null,
    val status: String = "active",
    val stepCaption: String? = null,
    val speechText: String? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("app", app.toJson())
        put("from_signature", fromSignature)
        put("to_signature", toSignature)
        put("target", target.toJson())
        put("action", action)
        put("source", source)
        put("verified_count", verifiedCount)
        put("fail_count", failCount)
        put("last_verified", lastVerified ?: JSONObject.NULL)
        put("status", status)
        put("step_caption", stepCaption ?: JSONObject.NULL)
        put("speech_text", speechText ?: JSONObject.NULL)
    }
}

data class NavDescriptionsDto(
    val en: List<String> = emptyList(),
    val ta: List<String> = emptyList(),
    val hi: List<String> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("en", JSONArray(en))
        put("ta", JSONArray(ta))
        put("hi", JSONArray(hi))
    }
}

data class NavDestinationDto(
    val id: String,
    val app: NavAppDto,
    val screenSignature: String,
    val targetControl: NavElementDto? = null,
    val breadcrumb: String,
    val descriptions: NavDescriptionsDto,
    val sensitive: Boolean = false,
    val source: String = "crawl",
    val needsReview: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("app", app.toJson())
        put("screen_signature", screenSignature)
        put("target_control", targetControl?.toJson() ?: JSONObject.NULL)
        put("breadcrumb", breadcrumb)
        put("descriptions", descriptions.toJson())
        put("sensitive", sensitive)
        put("source", source)
        put("needs_review", needsReview)
    }
}

data class ScreenDiffDto(
    val baseSnapshotId: String,
    val snapshotId: String,
    val packageName: String,
    val screenSignature: String? = null,
    val keyboardVisible: Boolean = false,
    val sensitive: Boolean = false,
    val truncated: Boolean = false,
    val added: List<ElementDto> = emptyList(),
    val updated: List<ElementDto> = emptyList(),
    val removedIds: List<String> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("base_snapshot_id", baseSnapshotId)
        put("snapshot_id", snapshotId)
        put("package", packageName)
        put("screen_signature", screenSignature ?: JSONObject.NULL)
        put("keyboard_visible", keyboardVisible)
        put("sensitive", sensitive)
        put("truncated", truncated)
        put("added", JSONArray(added.map { it.toJson() }))
        put("updated", JSONArray(updated.map { it.toJson() }))
        put("removed_ids", JSONArray(removedIds))
    }
}

sealed class StreamMessageDto {
    abstract val type: String
    abstract val seq: Int

    data class Utterance(
        override val seq: Int,
        val text: String,
        val detectedLanguage: String? = null,
        val sttProvider: String? = null,
        val sttLatencyMs: Int? = null,
        val audioSeconds: Double = 0.0,
        val screen: ScreenSnapshotDto? = null,
    ) : StreamMessageDto() {
        override val type: String = "utterance"
        fun toJson(): JSONObject = JSONObject().apply {
            put("type", type)
            put("seq", seq)
            put("text", text)
            put("detected_language", detectedLanguage ?: JSONObject.NULL)
            put("stt_provider", sttProvider ?: JSONObject.NULL)
            put("stt_latency_ms", sttLatencyMs ?: JSONObject.NULL)
            put("audio_seconds", audioSeconds)
            put("screen", screen?.toJson() ?: JSONObject.NULL)
        }
    }

    data class ScreenSnapshotMsg(
        override val seq: Int,
        val screen: ScreenSnapshotDto,
        val stepId: String? = null,
        val planAhead: Boolean = false,
    ) : StreamMessageDto() {
        override val type: String = "screen_snapshot"
        fun toJson(): JSONObject = JSONObject().apply {
            put("type", type)
            put("seq", seq)
            put("screen", screen.toJson())
            put("step_id", stepId ?: JSONObject.NULL)
            put("plan_ahead", planAhead)
        }
    }

    data class ScreenDiffMsg(
        override val seq: Int,
        val diff: ScreenDiffDto,
        val stepId: String? = null,
        val planAhead: Boolean = false,
    ) : StreamMessageDto() {
        override val type: String = "screen_diff"
        fun toJson(): JSONObject = JSONObject().apply {
            put("type", type)
            put("seq", seq)
            put("diff", diff.toJson())
            put("step_id", stepId ?: JSONObject.NULL)
            put("plan_ahead", planAhead)
        }
    }

    data class TapObserved(
        override val seq: Int,
        val stepId: String? = null,
        val elementId: String? = null,
        val screenSignature: String? = null,
        val snapshotId: String? = null,
    ) : StreamMessageDto() {
        override val type: String = "tap_observed"
        fun toJson(): JSONObject = JSONObject().apply {
            put("type", type)
            put("seq", seq)
            put("step_id", stepId ?: JSONObject.NULL)
            put("element_id", elementId ?: JSONObject.NULL)
            put("screen_signature", screenSignature ?: JSONObject.NULL)
            put("snapshot_id", snapshotId ?: JSONObject.NULL)
        }
    }

    data class StepDirective(
        override val seq: Int,
        val directive: DirectiveDto,
    ) : StreamMessageDto() {
        override val type: String = "step_directive"
    }

    data class PlanMsg(
        override val seq: Int,
        val planJson: JSONObject,
        val directive: DirectiveDto? = null,
    ) : StreamMessageDto() {
        override val type: String = "plan"
    }

    data class Speak(
        override val seq: Int,
        val speechText: String,
        val captionText: String,
        val chips: List<String> = emptyList(),
    ) : StreamMessageDto() {
        override val type: String = "speak"
    }

    data class Halt(
        override val seq: Int,
        val reason: String,
        val speechText: String,
        val captionText: String,
    ) : StreamMessageDto() {
        override val type: String = "halt"
    }

    data class Ack(
        override val seq: Int,
        val ackSeq: Int,
        val resumed: Boolean = false,
        val sessionId: String? = null,
    ) : StreamMessageDto() {
        override val type: String = "ack"
    }

    data class Error(
        override val seq: Int,
        val code: String,
        val message: String,
        val retryable: Boolean = false,
    ) : StreamMessageDto() {
        override val type: String = "error"
    }

    companion object {
        fun fromJson(obj: JSONObject): StreamMessageDto {
            val seq = obj.optInt("seq", 0)
            return when (obj.getString("type")) {
                "step_directive" -> StepDirective(
                    seq = seq,
                    directive = DirectiveDto.fromJson(obj.getJSONObject("directive")),
                )
                "plan" -> PlanMsg(
                    seq = seq,
                    planJson = obj.getJSONObject("plan"),
                    directive = obj.optJSONObject("directive")?.let { DirectiveDto.fromJson(it) },
                )
                "speak" -> {
                    val chipsArr = obj.optJSONArray("chips")
                    val chips = if (chipsArr != null) {
                        (0 until chipsArr.length()).map { chipsArr.getString(it) }
                    } else emptyList()
                    Speak(
                        seq = seq,
                        speechText = obj.getString("speech_text"),
                        captionText = obj.getString("caption_text"),
                        chips = chips,
                    )
                }
                "halt" -> Halt(
                    seq = seq,
                    reason = obj.getString("reason"),
                    speechText = obj.getString("speech_text"),
                    captionText = obj.getString("caption_text"),
                )
                "ack" -> Ack(
                    seq = seq,
                    ackSeq = obj.optInt("ack_seq", 0),
                    resumed = obj.optBoolean("resumed", false),
                    sessionId = obj.optString("session_id").ifBlank { null },
                )
                "error" -> Error(
                    seq = seq,
                    code = obj.optString("code", "UNKNOWN"),
                    message = obj.optString("message", ""),
                    retryable = obj.optBoolean("retryable", false),
                )
                else -> Error(
                    seq = seq,
                    code = "UNSUPPORTED_MESSAGE",
                    message = "Unknown stream message type",
                    retryable = false,
                )
            }
        }
    }
}
