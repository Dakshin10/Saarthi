package ai.saarthi.voice

import ai.saarthi.session.SessionCoordinator

/**
 * Turn-gated voice state & transcript router (Android-free, unit-testable).
 *
 * Tracks the active STT provider ("wispr" vs explicit opt-in "android_speech") per turn
 * and ensures stale STT transcripts or errors never mutate UI state or trigger actions.
 */
class VoiceTurnRouter(
    private val coordinator: SessionCoordinator,
) {
    companion object {
        const val PROVIDER_WISPR = "wispr"
        const val PROVIDER_ANDROID_SPEECH = "android_speech"
    }

    enum class VoiceState { IDLE, LISTENING, THINKING, ERROR }

    sealed interface Outcome {
        data class IgnoredStaleTurn(val turn: Int) : Outcome
        data class Command(
            val command: ControlGrammar.Command,
            val provider: String = PROVIDER_WISPR,
        ) : Outcome
        data class Utterance(
            val text: String,
            val language: String?,
            val provider: String = PROVIDER_WISPR,
        ) : Outcome
        data class Error(
            val code: String,
            val provider: String = PROVIDER_WISPR,
        ) : Outcome
    }

    @Volatile
    var state: VoiceState = VoiceState.IDLE
        private set

    @Volatile
    var activeTurn: Int = 0
        private set

    @Volatile
    var activeProvider: String = PROVIDER_WISPR
        private set

    fun beginListening(provider: String = PROVIDER_WISPR): Int {
        val turn = coordinator.newTurn()
        activeTurn = turn
        activeProvider = provider
        state = VoiceState.LISTENING
        return turn
    }

    fun markThinking(turn: Int): Boolean {
        if (!coordinator.isCurrentTurn(turn)) return false
        state = VoiceState.THINKING
        return true
    }

    fun cancelVoice(): Int {
        val turn = coordinator.newTurn()
        activeTurn = turn
        state = VoiceState.IDLE
        return turn
    }

    fun onTranscript(turn: Int, text: String, detectedLanguage: String?): Outcome {
        if (!coordinator.isCurrentTurn(turn)) {
            return Outcome.IgnoredStaleTurn(turn)
        }
        state = VoiceState.IDLE
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            return Outcome.Error("EMPTY_TRANSCRIPT", activeProvider)
        }
        val cmd = ControlGrammar.match(trimmed)
        if (cmd != null) {
            return Outcome.Command(cmd, activeProvider)
        }
        return Outcome.Utterance(trimmed, detectedLanguage, activeProvider)
    }

    fun onError(turn: Int, code: String): Outcome {
        if (!coordinator.isCurrentTurn(turn)) {
            return Outcome.IgnoredStaleTurn(turn)
        }
        state = VoiceState.ERROR
        return Outcome.Error(code, activeProvider)
    }
}
