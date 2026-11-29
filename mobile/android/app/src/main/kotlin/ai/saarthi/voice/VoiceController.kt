package ai.saarthi.voice

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * VoiceController (P5, 02 §2-8) — captures 16 kHz mono PCM16, runs VAD + Packetizer,
 * enforces half-duplex barge-in (A19), and detects silent background mic (A18).
 */
class VoiceController(
    private val ttsSpeaker: TtsSpeaker,
    private val streamer: WisprStreamer,
    private val fallback: FallbackRecognizer,
) {
    companion object {
        const val SAMPLE_RATE = 16_000
        const val FRAME_SAMPLES = 320 // 20 ms

        @Volatile
        var isAnyListening: Boolean = false
            private set
    }

    interface Callback {
        fun onSilentMicDetected()
        fun onAccidentalTap()
        fun onRepromptNoSpeech()
        fun onNoSpeechStop()
        fun onPacketReady(packet: Packetizer.Packet)
        fun onRecorderError(code: String) {}
    }

    private var recordJob: Job? = null
    private var audioRecord: AudioRecord? = null
    private var forwardCaptureMode = false

    @Volatile
    var isListening: Boolean = false
        private set

    fun isForwardCaptureMode(): Boolean = forwardCaptureMode

    /**
     * Half-duplex barge-in (A19): tap during TTS immediately stops TTS and opens mic.
     */
    fun startListening(scope: CoroutineScope, callback: Callback) {
        ttsSpeaker.stop()
        stopListening()
        isListening = true
        isAnyListening = true

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(FRAME_SAMPLES * 4)

        val recorder = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf,
            )
        }.getOrNull()
        if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { recorder?.release() }
            isListening = false
            isAnyListening = false
            callback.onRecorderError("AUDIO_INIT_FAILED")
            return
        }
        audioRecord = recorder

        if (NoiseSuppressor.isAvailable()) {
            NoiseSuppressor.create(recorder.audioSessionId)?.enabled = true
        }
        if (AutomaticGainControl.isAvailable()) {
            AutomaticGainControl.create(recorder.audioSessionId)?.enabled = true
        }

        val vad = Vad()
        val packetizer = Packetizer()
        vad.reset()
        val startedOk = runCatching { recorder.startRecording() }.isSuccess
        if (!startedOk) {
            stopListening()
            callback.onRecorderError("AUDIO_INIT_FAILED")
            return
        }

        recordJob = scope.launch(Dispatchers.IO) {
            val frame = ShortArray(FRAME_SAMPLES)
            var zeroFrames = 0
            var packetsSent = 0

            while (isActive) {
                val read = recorder.read(frame, 0, FRAME_SAMPLES)
                if (read <= 0) continue

                // A18: all-zero audio for 1 s (50 frames) triggers forward-capture mode
                if (frame.all { it == 0.toShort() }) {
                    zeroFrames++
                    if (zeroFrames >= 50) {
                        forwardCaptureMode = true
                        callback.onSilentMicDetected()
                        break
                    }
                } else {
                    zeroFrames = 0
                }

                for (pkt in packetizer.pushFrame(frame)) {
                    packetsSent++
                    callback.onPacketReady(pkt)
                    streamer.sendPacket(pkt)
                }

                when (vad.onFrame(frame)) {
                    Vad.Action.CONTINUE -> Unit
                    Vad.Action.REPROMPT_NO_SPEECH -> callback.onRepromptNoSpeech()
                    Vad.Action.STOP_NO_SPEECH -> {
                        callback.onNoSpeechStop()
                        break
                    }
                    Vad.Action.ACCIDENTAL_TAP -> {
                        callback.onAccidentalTap()
                        break
                    }
                    Vad.Action.COMMIT -> {
                        packetizer.flush()?.let { last ->
                            packetsSent++
                            callback.onPacketReady(last)
                            streamer.sendPacket(last)
                        }
                        streamer.commit(packetsSent)
                        break
                    }
                }
            }
            stopListening()
        }
    }

    fun stopListening() {
        isListening = false
        isAnyListening = false
        recordJob?.cancel()
        recordJob = null
        runCatching {
            audioRecord?.stop()
            audioRecord?.release()
        }
        audioRecord = null
    }
}
