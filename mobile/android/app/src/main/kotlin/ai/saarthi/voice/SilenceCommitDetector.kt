package ai.saarthi.voice

/**
 * Energy-based silence detector for WisprStreamer auto-commit (~800 ms default).
 * Wispr returns final transcripts only after receiving a commit message.
 */
class SilenceCommitDetector(
    private val silenceCommitMs: Long = DEFAULT_SILENCE_COMMIT_MS,
    private val energyThreshold: Float = DEFAULT_ENERGY_THRESHOLD,
    private val minVoicedMs: Long = DEFAULT_MIN_VOICED_MS,
) {
    companion object {
        const val DEFAULT_SILENCE_COMMIT_MS = 800L
        const val DEFAULT_ENERGY_THRESHOLD = 0.02f
        const val DEFAULT_MIN_VOICED_MS = 200L
    }

    private var firstVoiceMs: Long? = null
    private var lastVoiceMs: Long? = null
    private var totalVoicedMs: Long = 0L
    private var committed: Boolean = false

    fun reset() {
        firstVoiceMs = null
        lastVoiceMs = null
        totalVoicedMs = 0L
        committed = false
    }

    /**
     * Feed normalized RMS energy and frame duration (ms) at [nowMs].
     * Returns true once when speech has been detected and followed by [silenceCommitMs] of silence.
     */
    fun onEnergy(rmsVolume: Float, frameDurationMs: Long = 1000L, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (committed) return false

        if (rmsVolume >= energyThreshold) {
            if (firstVoiceMs == null) firstVoiceMs = nowMs
            lastVoiceMs = nowMs
            totalVoicedMs += frameDurationMs
            return false
        }

        val lastV = lastVoiceMs ?: return false
        if (totalVoicedMs >= minVoicedMs && (nowMs - lastV) >= silenceCommitMs) {
            committed = true
            return true
        }
        return false
    }
}
