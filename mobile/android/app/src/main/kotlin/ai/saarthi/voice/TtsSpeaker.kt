package ai.saarthi.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * TtsSpeaker (P9, 02 §9) — pre-warmed Android TextToSpeech for ta-IN / en-IN.
 * - Default rate 0.85f (SLOWER -0.1f down to 0.6f)
 * - AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK so background media ducks without stopping
 * - Sentence chunking (<= 2 sentences per utterance)
 * - Replay cache for instant REPEAT without backend call
 */
class TtsSpeaker(
    private val context: Context,
    private val isListeningCheck: () -> Boolean = { VoiceController.isAnyListening },
) {

    private var tts: TextToSpeech? = null
    private var ready = false
    private var speechRate = 0.85f
    private var lastSpokenText: String? = null
    private var lastLocale: Locale = Locale("ta", "IN")
    private var pendingText: String? = null
    private var pendingLocale: Locale = lastLocale
    var onSpeakingStateChanged: ((Boolean) -> Unit)? = null

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var focusRequest: AudioFocusRequest? = null
    private var mediaPlayer: MediaPlayer? = null

    fun init(onReady: (Boolean) -> Unit = {}) {
        tts = TextToSpeech(context) { status ->
            ready = status == TextToSpeech.SUCCESS
            if (ready) {
                tts?.setSpeechRate(speechRate)
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        onSpeakingStateChanged?.invoke(true)
                    }
                    override fun onDone(utteranceId: String?) {
                        abandonFocus()
                        onSpeakingStateChanged?.invoke(false)
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        abandonFocus()
                        onSpeakingStateChanged?.invoke(false)
                    }
                })
                val queued = pendingText
                val queuedLocale = pendingLocale
                pendingText = null
                if (!queued.isNullOrBlank()) {
                    speak(queued, queuedLocale)
                }
            }
            onReady(ready)
        }
    }

    fun isLocaleAvailable(locale: Locale): Boolean {
        val res = tts?.isLanguageAvailable(locale) ?: TextToSpeech.LANG_MISSING_DATA
        return res >= TextToSpeech.LANG_AVAILABLE
    }

    fun isTamilAvailable(): Boolean = isLocaleAvailable(Locale("ta", "IN"))

    fun isHindiAvailable(): Boolean = isLocaleAvailable(Locale("hi", "IN"))

    fun speak(text: String, locale: Locale = lastLocale, audioUrl: String? = null) {
        if (text.isBlank()) return
        lastSpokenText = text
        lastLocale = locale
        if (isListeningCheck()) return

        if (!audioUrl.isNullOrBlank() && tryPlayCachedAudio(audioUrl)) {
            return
        }
        speakViaAndroidTts(text, locale)
    }

    private fun tryPlayCachedAudio(audioUrl: String): Boolean {
        return try {
            stopMediaPlayer()
            requestDuckFocus()
            val player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                setDataSource(audioUrl)
                setOnPreparedListener { it.start() }
                setOnCompletionListener { abandonFocus() }
                setOnErrorListener { _, _, _ ->
                    abandonFocus()
                    lastSpokenText?.let { speakViaAndroidTts(it, lastLocale) }
                    true
                }
                prepareAsync()
            }
            mediaPlayer = player
            true
        } catch (_: Exception) {
            stopMediaPlayer()
            false
        }
    }

    private fun stopMediaPlayer() {
        runCatching {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        }
        mediaPlayer = null
    }

    private fun speakViaAndroidTts(text: String, locale: Locale) {
        if (!ready) {
            pendingText = text
            pendingLocale = locale
            return
        }
        val scriptSafeLocale = IndianLanguageScript.safeTtsLocale(text, locale)
        val targetLocale = when {
            isLocaleAvailable(scriptSafeLocale) -> scriptSafeLocale
            scriptSafeLocale.language == "en" -> Locale.ENGLISH
            else -> Locale("en", "IN")
        }
        tts?.language = targetLocale
        tts?.setSpeechRate(speechRate)
        requestDuckFocus()

        val chunks = chunkSentences(text, maxSentences = 2)
        chunks.forEachIndexed { idx, chunk ->
            val mode = if (idx == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            tts?.speak(chunk, mode, null, "saarthi_$idx")
        }
    }

    /** True while Android TTS or cached audio is still playing. */
    fun isSpeaking(): Boolean =
        tts?.isSpeaking == true || runCatching { mediaPlayer?.isPlaying == true }.getOrDefault(false) ||
            pendingText != null

    fun repeat() {
        lastSpokenText?.let { speak(it, lastLocale) }
    }

    fun slower() {
        speechRate = maxOf(0.6f, speechRate - 0.1f)
        repeat()
    }

    fun stop() {
        pendingText = null
        stopMediaPlayer()
        tts?.stop()
        abandonFocus()
        onSpeakingStateChanged?.invoke(false)
    }

    fun shutdown() {
        stop()
        tts?.shutdown()
    }

    private fun chunkSentences(text: String, maxSentences: Int): List<String> {
        val sentences = text.split(Regex("(?<=[.!?])\\s+")).filter { it.isNotBlank() }
        return if (sentences.size <= maxSentences) listOf(text)
        else sentences.chunked(maxSentences).map { it.joinToString(" ") }
    }

    private fun requestDuckFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .build()
            focusRequest = req
            audioManager.requestAudioFocus(req)
        }
    }

    private fun abandonFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        }
    }
}
