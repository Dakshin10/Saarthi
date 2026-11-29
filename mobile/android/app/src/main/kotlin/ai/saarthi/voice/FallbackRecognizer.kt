package ai.saarthi.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/**
 * FallbackRecognizer (P5, 02 §8, H6) — L2 Wispr REST & L3 Android SpeechRecognizer
 * fallback chain with 5-minute circuit breaker.
 * After 2 consecutive Wispr failures, routes to Android SpeechRecognizer for 5 minutes.
 */
class FallbackRecognizer(
    private val circuitBreakMs: Long = 5 * 60 * 1000L,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build(),
) {
    enum class Tier { L1_WISPR_WS, L2_WISPR_REST, L3_ANDROID_STT, L4_TYPED_INPUT }

    private var consecutiveErrors = 0
    private var openUntilMs = 0L

    fun currentTier(nowMs: Long = System.currentTimeMillis(), networkAvailable: Boolean = true): Tier {
        if (!networkAvailable) return Tier.L4_TYPED_INPUT
        if (nowMs < openUntilMs) return Tier.L3_ANDROID_STT
        return Tier.L1_WISPR_WS
    }

    fun recordWisprFailure(nowMs: Long = System.currentTimeMillis()): Tier {
        consecutiveErrors++
        if (consecutiveErrors >= 2) {
            openUntilMs = nowMs + circuitBreakMs
            return Tier.L3_ANDROID_STT
        }
        return Tier.L2_WISPR_REST
    }

    fun recordWisprSuccess() {
        consecutiveErrors = 0
        openUntilMs = 0L
    }

    /** L2 Wispr REST fallback: encodes 16 kHz mono PCM16 as WAV and posts to Wispr REST API. */
    fun recognizeViaWisprRest(
        restUrl: String,
        token: String,
        pcm16: ShortArray,
        sampleRate: Int = 16_000,
        language: String = "en-IN",
    ): String? {
        if (token.isBlank() || pcm16.isEmpty()) return null
        val wavBytes = encodePcm16AsWav(pcm16, sampleRate)
        val b64 = Base64.encodeToString(wavBytes, Base64.NO_WRAP)
        val payload = JSONObject().apply {
            put("audio", b64)
            put("languages", JSONArray(listOf(language)))
        }
        val req = Request.Builder()
            .url(restUrl)
            .addHeader("Authorization", "Bearer $token")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    recordWisprFailure()
                    return@use null
                }
                val text = JSONObject(resp.body?.string() ?: "{}").optString("text", "").trim()
                if (text.isNotEmpty()) {
                    recordWisprSuccess()
                    text
                } else {
                    null
                }
            }
        }.onFailure { recordWisprFailure() }.getOrNull()
    }

    /** L3 Android SpeechRecognizer fallback (must run on main looper). */
    fun startAndroidSpeechFallback(
        context: Context,
        languageTag: String = "en-IN",
        onResult: (String) -> Unit,
        onError: (Int) -> Unit,
    ) {
        Handler(Looper.getMainLooper()).post {
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                onError(SpeechRecognizer.ERROR_CLIENT)
                return@post
            }
            val sr = SpeechRecognizer.createSpeechRecognizer(context)
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
                override fun onError(error: Int) {
                    sr.destroy()
                    onError(error)
                }
                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val best = matches?.firstOrNull()?.trim().orEmpty()
                    sr.destroy()
                    if (best.isNotEmpty()) onResult(best) else onError(SpeechRecognizer.ERROR_NO_MATCH)
                }
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            sr.startListening(intent)
        }
    }

    internal fun encodePcm16AsWav(pcm16: ShortArray, sampleRate: Int = 16_000): ByteArray {
        val dataLen = pcm16.size * 2
        val byteRate = sampleRate * 2
        val riffLen = 36 + dataLen
        val out = ByteArrayOutputStream(44 + dataLen)
        fun writeInt(v: Int) {
            out.write(v and 0xff)
            out.write((v shr 8) and 0xff)
            out.write((v shr 16) and 0xff)
            out.write((v shr 24) and 0xff)
        }
        fun writeShort(v: Int) {
            out.write(v and 0xff)
            out.write((v shr 8) and 0xff)
        }
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        writeInt(riffLen)
        out.write("WAVE".toByteArray(Charsets.US_ASCII))
        out.write("fmt ".toByteArray(Charsets.US_ASCII))
        writeInt(16)
        writeShort(1)
        writeShort(1)
        writeInt(sampleRate)
        writeInt(byteRate)
        writeShort(2)
        writeShort(16)
        out.write("data".toByteArray(Charsets.US_ASCII))
        writeInt(dataLen)
        for (s in pcm16) {
            val v = s.toInt()
            out.write(v and 0xff)
            out.write((v shr 8) and 0xff)
        }
        return out.toByteArray()
    }
}
