package ai.saarthi.session

import android.content.Context
import org.json.JSONObject

/**
 * Persists lightweight process-death resume metadata ({plan_id, step_index, recovery_count} plus
 * sanitized step JSON) in app-private SharedPreferences so if Android kills the accessibility
 * service mid-guide, rebinding can resume at the interrupted step rather than restarting from 0.
 * Zero PII / screen text / coordinates are stored.
 */
object SessionResumeStore {
    private const val PREFS_NAME = "saarthi_session_resume"
    private const val KEY_STATE = "resume_state_json"
    const val DEFAULT_MAX_AGE_MS = 15 * 60 * 1000L

    data class ResumeState(
        val planId: String? = null,
        val targetPackage: String? = null,
        val stepsJson: String,
        val goalPostJson: String? = null,
        val completionText: String = "",
        val language: String = "en",
        val stepIndex: Int = 0,
        val recoveries: Int = 0,
        val savedAtMs: Long = 0L,
    ) {
        fun isFresh(nowMs: Long, maxAgeMs: Long = DEFAULT_MAX_AGE_MS): Boolean =
            stepsJson.isNotBlank() && savedAtMs > 0L && (nowMs - savedAtMs) in 0L..maxAgeMs

        fun toJsonString(): String = JSONObject().apply {
            if (!planId.isNullOrBlank()) put("plan_id", planId)
            if (!targetPackage.isNullOrBlank()) put("target_package", targetPackage)
            put("steps_json", stepsJson)
            if (!goalPostJson.isNullOrBlank()) put("goal_post_json", goalPostJson)
            put("completion_text", completionText)
            put("language", language)
            put("step_index", stepIndex.coerceAtLeast(0))
            put("recoveries", recoveries.coerceAtLeast(0))
            put("saved_at_ms", savedAtMs)
        }.toString()

        companion object {
            fun fromJsonString(raw: String?): ResumeState? {
                if (raw.isNullOrBlank()) return null
                return runCatching {
                    val obj = JSONObject(raw)
                    val steps = obj.optString("steps_json", "")
                    if (steps.isBlank()) return@runCatching null
                    ResumeState(
                        planId = obj.optString("plan_id", "").takeIf { it.isNotBlank() },
                        targetPackage = obj.optString("target_package", "").takeIf { it.isNotBlank() },
                        stepsJson = steps,
                        goalPostJson = obj.optString("goal_post_json", "").takeIf { it.isNotBlank() },
                        completionText = obj.optString("completion_text", ""),
                        language = obj.optString("language", "en").ifBlank { "en" },
                        stepIndex = obj.optInt("step_index", 0).coerceAtLeast(0),
                        recoveries = obj.optInt("recoveries", 0).coerceAtLeast(0),
                        savedAtMs = obj.optLong("saved_at_ms", 0L),
                    )
                }.getOrNull()
            }
        }
    }

    fun save(context: Context, state: ResumeState) {
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_STATE, state.toJsonString())
                .apply()
        }
    }

    fun loadFresh(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
    ): ResumeState? = runCatching {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_STATE, null)
        val parsed = ResumeState.fromJsonString(raw) ?: return@runCatching null
        if (parsed.isFresh(nowMs, maxAgeMs)) {
            parsed
        } else {
            clear(context)
            null
        }
    }.getOrNull()

    fun clear(context: Context) {
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_STATE)
                .apply()
        }
    }
}
