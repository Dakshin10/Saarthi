package ai.saarthi.voice

import kotlin.math.sqrt

/**
 * Packetizer — groups 20 ms PCM16 frames (320 samples @ 16 kHz) into 1.0 s packets (16 000 samples).
 * Last packet is zero-padded to exactly 16 000 samples. Computes normalized RMS volume in [0, 1].
 * (P5, 02-voice-pipeline-wispr-flow.md)
 */
class Packetizer {
    companion object {
        const val SAMPLE_RATE = 16_000
        const val SAMPLES_PER_PACKET = 16_000
    }

    data class Packet(
        val position: Int,
        val pcm16: ShortArray,
        val rmsVolume: Float,
    )

    private val buffer = ShortArray(SAMPLES_PER_PACKET)
    private var filled = 0
    private var nextPosition = 0

    fun pushFrame(frame: ShortArray): List<Packet> {
        val out = mutableListOf<Packet>()
        var offset = 0
        while (offset < frame.size) {
            val toCopy = minOf(frame.size - offset, SAMPLES_PER_PACKET - filled)
            System.arraycopy(frame, offset, buffer, filled, toCopy)
            filled += toCopy
            offset += toCopy
            if (filled == SAMPLES_PER_PACKET) {
                out.add(emitPacket())
            }
        }
        return out
    }

    fun flush(): Packet? {
        if (filled == 0) return null
        for (i in filled until SAMPLES_PER_PACKET) {
            buffer[i] = 0
        }
        return emitPacket()
    }

    private fun emitPacket(): Packet {
        val copy = buffer.copyOf()
        val rms = computeNormalizedRms(copy)
        filled = 0
        return Packet(position = nextPosition++, pcm16 = copy, rmsVolume = rms)
    }

    private fun computeNormalizedRms(samples: ShortArray): Float {
        var sumSq = 0.0
        for (s in samples) {
            val norm = s / 32768.0
            sumSq += norm * norm
        }
        return sqrt(sumSq / samples.size).toFloat().coerceIn(0f, 1f)
    }
}
