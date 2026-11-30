package ai.saarthi.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * Records one spoken utterance as a 16 kHz mono PCM16 WAV clip with energy-based endpointing:
 * stops after [END_SILENCE_MS] of silence once speech started, after [NO_SPEECH_TIMEOUT_MS]
 * without speech (returns null), at [MAX_CLIP_MS], or when [requestStop] is called.
 * Blocking: call from a background thread.
 */
class VoiceClipRecorder(
    private val onLevel: (Float) -> Unit = {},
) {
    companion object {
        const val SAMPLE_RATE = 16_000
        private const val FRAME_SAMPLES = 320 // 20 ms
        private const val FRAME_MS = 20
        private const val END_SILENCE_MS = 1_100
        private const val NO_SPEECH_TIMEOUT_MS = 7_000
        private const val MAX_CLIP_MS = 20_000
        private const val MIN_SPEECH_MS = 240
        private const val NOISE_CALIBRATION_FRAMES = 10
        private const val SPEECH_RMS_FLOOR = 900.0
        private const val SPEECH_OVER_NOISE = 2.6
        private const val LEVEL_FULL_SCALE = 6000.0
    }

    @Volatile
    private var stopRequested = false

    fun requestStop() {
        stopRequested = true
    }

    /** Returns a WAV clip, or null when no speech was heard or the mic is unavailable. */
    @SuppressLint("MissingPermission")
    fun recordUtterance(): ByteArray? {
        stopRequested = false
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) return null
        val record = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, FRAME_SAMPLES * 2 * 8),
            )
        }.getOrNull() ?: return null
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return null
        }
        val pcm = ByteArrayOutputStream()
        val frame = ShortArray(FRAME_SAMPLES)
        var elapsedMs = 0
        var speechMs = 0
        var silenceMs = 0
        var noise = 0.0
        var calibrated = 0
        var speechStarted = false
        try {
            record.startRecording()
            while (!stopRequested && elapsedMs < MAX_CLIP_MS) {
                val n = record.read(frame, 0, FRAME_SAMPLES)
                if (n <= 0) break
                elapsedMs += FRAME_MS
                val rms = rms(frame, n)
                onLevel((rms / LEVEL_FULL_SCALE).coerceIn(0.0, 1.0).toFloat())
                if (calibrated < NOISE_CALIBRATION_FRAMES) {
                    noise += rms / NOISE_CALIBRATION_FRAMES
                    calibrated++
                }
                val threshold = maxOf(SPEECH_RMS_FLOOR, noise * SPEECH_OVER_NOISE)
                val isSpeech = calibrated >= NOISE_CALIBRATION_FRAMES && rms > threshold
                appendPcm(pcm, frame, n)
                if (isSpeech) {
                    speechMs += FRAME_MS
                    silenceMs = 0
                    if (speechMs >= MIN_SPEECH_MS) speechStarted = true
                } else {
                    silenceMs += FRAME_MS
                }
                if (speechStarted && silenceMs >= END_SILENCE_MS) break
                if (!speechStarted && elapsedMs >= NO_SPEECH_TIMEOUT_MS) break
            }
        } finally {
            runCatching { record.stop() }
            record.release()
            onLevel(0f)
        }
        // A manual stop after some speech still counts as an utterance.
        if (!speechStarted && speechMs == 0) return null
        return wrapWav(pcm.toByteArray())
    }

    private fun rms(frame: ShortArray, n: Int): Double {
        var sum = 0.0
        for (i in 0 until n) sum += frame[i].toDouble() * frame[i]
        return sqrt(sum / n)
    }

    private fun appendPcm(out: ByteArrayOutputStream, frame: ShortArray, n: Int) {
        val bb = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until n) bb.putShort(frame[i])
        out.write(bb.array())
    }

    private fun wrapWav(pcm: ByteArray): ByteArray {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray())
        header.putInt(36 + pcm.size)
        header.put("WAVE".toByteArray())
        header.put("fmt ".toByteArray())
        header.putInt(16)
        header.putShort(1) // PCM
        header.putShort(1) // mono
        header.putInt(SAMPLE_RATE)
        header.putInt(SAMPLE_RATE * 2)
        header.putShort(2)
        header.putShort(16)
        header.put("data".toByteArray())
        header.putInt(pcm.size)
        return header.array() + pcm
    }
}
