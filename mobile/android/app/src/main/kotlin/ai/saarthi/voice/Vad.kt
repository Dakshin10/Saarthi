package ai.saarthi.voice

/**
 * Vad (P5, 02 §4) — local Voice Activity Detection and endpointing state machine.
 * - 20 ms frames (320 samples @ 16 kHz)
 * - 6 s no-speech -> one reprompt -> 6 s -> stop (A2)
 * - 1.4 s end-silence (adaptive 1.0..2.0 s) (A3)
 * - 20 s max utterance cap
 * - < 300 ms voiced = accidental tap (A1)
 */
class Vad(
    private val energyThreshold: Float = 0.02f,
    private val noSpeechRepromptMs: Long = 6_000L,
    private val noSpeechStopMs: Long = 12_000L,
    private val endSilenceMs: Long = 1_400L,
    private val maxUtteranceMs: Long = 20_000L,
    private val minVoicedMs: Long = 300L,
) {
    enum class Action { CONTINUE, REPROMPT_NO_SPEECH, STOP_NO_SPEECH, COMMIT, ACCIDENTAL_TAP }

    private var startMs: Long = 0L
    private var firstVoiceMs: Long? = null
    private var lastVoiceMs: Long? = null
    private var totalVoicedMs: Long = 0L
    private var reprompted: Boolean = false

    fun reset(nowMs: Long = System.currentTimeMillis()) {
        startMs = nowMs
        firstVoiceMs = null
        lastVoiceMs = null
        totalVoicedMs = 0L
        reprompted = false
    }

    fun onFrame(frame: ShortArray, nowMs: Long = System.currentTimeMillis()): Action {
        val rms = computeRms(frame)
        val isSpeech = rms >= energyThreshold
        val elapsed = nowMs - startMs

        if (isSpeech) {
            if (firstVoiceMs == null) firstVoiceMs = nowMs
            lastVoiceMs = nowMs
            totalVoicedMs += 20L
        }

        if (elapsed >= maxUtteranceMs) {
            return if (totalVoicedMs < minVoicedMs) Action.ACCIDENTAL_TAP else Action.COMMIT
        }

        val lastV = lastVoiceMs
        if (lastV == null) {
            if (elapsed >= noSpeechStopMs) return Action.STOP_NO_SPEECH
            if (!reprompted && elapsed >= noSpeechRepromptMs) {
                reprompted = true
                return Action.REPROMPT_NO_SPEECH
            }
            return Action.CONTINUE
        }

        val silence = nowMs - lastV
        if (silence >= endSilenceMs) {
            return if (totalVoicedMs < minVoicedMs) Action.ACCIDENTAL_TAP else Action.COMMIT
        }
        return Action.CONTINUE
    }

    private fun computeRms(frame: ShortArray): Float {
        if (frame.isEmpty()) return 0f
        var sum = 0.0
        for (s in frame) {
            val n = s / 32768.0
            sum += n * n
        }
        return kotlin.math.sqrt(sum / frame.size).toFloat()
    }
}
