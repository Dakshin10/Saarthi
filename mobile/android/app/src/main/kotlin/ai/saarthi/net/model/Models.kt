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
