package ai.saarthi.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log

/**
 * FallbackRecognizer — manages Wispr Flow retry cooldown and explicit user-initiated
 * Android native SpeechRecognizer fallback.
 *
 * Rules:
 * - Wispr Flow is ALWAYS the primary/default STT provider.
 * - Android SpeechRecognizer is NEVER triggered silently or automatically on Wispr failure;
 *   it runs ONLY when the user explicitly selects "Try Android voice input".
 * - Zero raw audio or transcript text is ever logged.
 */
class FallbackRecognizer(
    private val circuitBreakMs: Long = 60_000L,
    private val maxConsecutiveFailures: Int = 2,
    private val speechAdapter: AndroidSpeechAdapter = PlatformAndroidSpeechAdapter(),
) {
    enum class Tier { WISPR_WS, WISPR_RETRY, TYPED_INPUT }

    interface AndroidSpeechAdapter {
        fun isAvailable(context: Context): Boolean
        fun start(
            context: Context,
            languageTag: String,
            onResult: (String) -> Unit,
            onError: (String) -> Unit,
        )
        fun cancel()
    }

    private var consecutiveErrors = 0
    private var openUntilMs = 0L

    @Synchronized
    fun currentTier(nowMs: Long = System.currentTimeMillis(), networkAvailable: Boolean = true): Tier {
        if (!networkAvailable) return Tier.TYPED_INPUT
        if (nowMs < openUntilMs) return Tier.TYPED_INPUT
        return Tier.WISPR_WS
    }

    @Synchronized
    fun recordWisprFailure(nowMs: Long = System.currentTimeMillis()): Tier {
        consecutiveErrors++
        if (consecutiveErrors >= maxConsecutiveFailures) {
            openUntilMs = nowMs + circuitBreakMs
            return Tier.TYPED_INPUT
        }
        return Tier.WISPR_RETRY
    }

    @Synchronized
    fun recordWisprSuccess() {
        consecutiveErrors = 0
        openUntilMs = 0L
    }

    @Synchronized
    fun resetForManualRetry() {
        consecutiveErrors = 0
        openUntilMs = 0L
    }

    @Synchronized
    fun consecutiveFailures(): Int = consecutiveErrors

    fun isAndroidSpeechAvailable(context: Context): Boolean =
        runCatching { speechAdapter.isAvailable(context) }.getOrDefault(false)

    /**
     * Explicit user-initiated fallback to Android's native SpeechRecognizer.
     * Never called automatically when Wispr Flow fails.
     */
    fun startAndroidSpeechFallback(
        context: Context,
        languageTag: String = "en-IN",
        onResult: (String) -> Unit,
        onError: (String) -> Unit,
    ) {
        if (!isAndroidSpeechAvailable(context)) {
            onError("ANDROID_SPEECH_UNAVAILABLE")
            return
        }
        speechAdapter.start(
            context = context,
            languageTag = languageTag,
            onResult = onResult,
            onError = onError,
        )
    }

    fun cancelAndroidSpeech() {
        runCatching { speechAdapter.cancel() }
    }

    private class PlatformAndroidSpeechAdapter : AndroidSpeechAdapter {
        private val mainHandler = Handler(Looper.getMainLooper())
        @Volatile
        private var activeRecognizer: SpeechRecognizer? = null

        override fun isAvailable(context: Context): Boolean =
            SpeechRecognizer.isRecognitionAvailable(context)

        override fun start(
            context: Context,
            languageTag: String,
            onResult: (String) -> Unit,
            onError: (String) -> Unit,
        ) {
            mainHandler.post {
                cleanupNow()
                if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                    onError("ANDROID_SPEECH_UNAVAILABLE")
                    return@post
                }
                val sr = runCatching { SpeechRecognizer.createSpeechRecognizer(context) }.getOrNull()
                if (sr == null) {
                    onError("ANDROID_SPEECH_UNAVAILABLE")
                    return@post
                }
                activeRecognizer = sr
                sr.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}

                    override fun onError(error: Int) {
                        val code = mapSpeechError(error)
                        runCatching { Log.w(TAG, "android_speech_error code=$code raw=$error") }
                        cleanupNow()
                        onError(code)
                    }

                    override fun onResults(results: Bundle?) {
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val best = matches?.firstOrNull()?.trim().orEmpty()
                        cleanupNow()
                        if (best.isNotEmpty()) {
                            onResult(best)
                        } else {
                            onError("ANDROID_SPEECH_NO_MATCH")
                        }
                    }
                })

                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(
                        RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                    )
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, languageTag)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                }
                runCatching { sr.startListening(intent) }.onFailure {
                    cleanupNow()
                    onError("ANDROID_SPEECH_FAILED")
                }
            }
        }

        override fun cancel() {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                cleanupNow()
            } else {
                mainHandler.post { cleanupNow() }
            }
        }

        private fun cleanupNow() {
            activeRecognizer?.let { sr ->
                runCatching {
                    sr.cancel()
                    sr.destroy()
                }
            }
            activeRecognizer = null
        }

        private fun mapSpeechError(error: Int): String = when (error) {
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "RECORD_AUDIO_DENIED"
            SpeechRecognizer.ERROR_NO_MATCH,
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
            -> "ANDROID_SPEECH_NO_MATCH"
            SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
            -> "ANDROID_SPEECH_NETWORK_ERROR"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
            SpeechRecognizer.ERROR_SERVER,
            SpeechRecognizer.ERROR_AUDIO,
            SpeechRecognizer.ERROR_CLIENT,
            -> "ANDROID_SPEECH_FAILED"
            else -> "ANDROID_SPEECH_FAILED"
        }
    }

    private companion object {
        private const val TAG = "SaarthiVoice"
    }
}
