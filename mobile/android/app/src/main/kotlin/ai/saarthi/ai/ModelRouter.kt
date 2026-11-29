package ai.saarthi.ai

/**
 * Routes tasks across on-device deterministic resolution vs. Saarthi's Gemini + Wispr backend.
 */
object ModelRouter {

    enum class Task {
        TARGET_RESOLUTION,
        INTENT_CLASSIFICATION,
        SCREEN_REASONING,
        VISUAL_IDENTIFICATION,
        AGENT_PLANNING,
        VOICE_INTERACTION,
    }

    data class Requirements(
        val needsVision: Boolean = false,
        val offline: Boolean = false,
        val visualFallbackEnabled: Boolean = false,
    )

    sealed interface Route {
        data class OnDevice(val reason: String) : Route
        data class BackendGemini(val reason: String) : Route
        data class WisprFlow(val reason: String) : Route
        data class Unavailable(val reason: String) : Route
    }

    private val ON_DEVICE_TASKS = setOf(Task.TARGET_RESOLUTION, Task.INTENT_CLASSIFICATION)

    fun route(task: Task, req: Requirements = Requirements()): Route {
        if (req.offline && task !in ON_DEVICE_TASKS) {
            return Route.Unavailable("device is offline and $task needs network")
        }
        return when (task) {
            Task.TARGET_RESOLUTION ->
                Route.OnDevice("ranked accessibility matching beats remote inference on latency and privacy")
            Task.INTENT_CLASSIFICATION ->
                Route.OnDevice("on-device fast grammar / intent check")
            Task.VOICE_INTERACTION ->
                Route.WisprFlow("Wispr Flow streaming STT + Android fallback")
            Task.VISUAL_IDENTIFICATION ->
                if (req.visualFallbackEnabled) {
                    Route.BackendGemini("blurred screenshot + numbered marks via Gemini vision")
                } else {
                    Route.Unavailable("visual fallback is off in Preferences")
                }
            Task.SCREEN_REASONING ->
                if (req.needsVision && !req.visualFallbackEnabled) {
                    Route.Unavailable("selection requires vision and visual fallback is off")
                } else {
                    Route.BackendGemini("Gemini reasoning over redacted snapshot" + if (req.needsVision) " + blurred crop" else "")
                }
            Task.AGENT_PLANNING ->
                Route.BackendGemini("LangGraph + Gemini planning over RedactedSnapshot")
        }
    }
}
