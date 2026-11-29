package ai.saarthi.voice

import ai.saarthi.session.SessionCoordinator

/**
 * Turn-gated voice state & transcript router (Android-free, unit-testable).
 *
 * Ensures stale STT transcripts or errors from an abandoned/superseded turn
 * never mutate UI state or trigger downstream actions.
 */
class VoiceTurnRouter(
    private val coordinator: SessionCoordinator,
) {
    enum class VoiceState { IDLE, LISTENING, THINKING, ERROR }

    sealed interface Outcome {
        data class IgnoredStaleTurn(val turn: Int) : Outcome
        data class Command(val command: ControlGrammar.Command) : Outcome
        data class Utterance(val text: String, val language: String?) : Outcome
        data class Error(val code: String) : Outcome
    }

    @Volatile
    var state: VoiceState = VoiceState.IDLE
        private set

    @Volatile
    var activeTurn: Int = 0
        private set

    fun beginListening(): Int {
        val turn = coordinator.newTurn()
        activeTurn = turn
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
            return Outcome.Error("EMPTY_TRANSCRIPT")
        }
        val cmd = ControlGrammar.match(trimmed)
        if (cmd != null) {
            return Outcome.Command(cmd)
        }
        return Outcome.Utterance(trimmed, detectedLanguage)
    }

    fun onError(turn: Int, code: String): Outcome {
        if (!coordinator.isCurrentTurn(turn)) {
            return Outcome.IgnoredStaleTurn(turn)
        }
        state = VoiceState.ERROR
        return Outcome.Error(code)
    }
}
