package ai.saarthi.voice

import ai.saarthi.net.TokenStore
import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * WisprStreamer — OkHttp WebSocket client for Wispr Flow Voice Interface.
 * - Authenticates via client_key=Bearer%20<JWT> short-lived token
 * - Sends optional Wispr context (redacted app name + on-screen UI labels)
 * - Auto-commits after ~800 ms of silence via SilenceCommitDetector or manual commitNow()
 */
class WisprStreamer(
    private val tokenStore: TokenStore,
    private val onRefreshToken: suspend () -> String?,
    private val silenceCommitMs: Long = SilenceCommitDetector.DEFAULT_SILENCE_COMMIT_MS,
    private val energyThreshold: Float = SilenceCommitDetector.DEFAULT_ENERGY_THRESHOLD,
) : SpeechRecognizer {
    interface Listener : SpeechRecognizer.Listener

    private val client = OkHttpClient.Builder()
        .readTimeout(10, TimeUnit.SECONDS)
        .connectTimeout(5, TimeUnit.SECONDS)
        .build()

    private val silenceDetector = SilenceCommitDetector(
        silenceCommitMs = silenceCommitMs,
        energyThreshold = energyThreshold,
    )
    private val packetsSent = AtomicInteger(0)
    private val committed = AtomicBoolean(false)

    private var webSocket: WebSocket? = null
    private var listener: SpeechRecognizer.Listener? = null
    private var retriedAuth = false

    companion object {
        fun buildClientAuthUrl(wsUrl: String, token: String): String {
            val clean = token.removePrefix("Bearer ").trim()
            val encoded = URLEncoder.encode("Bearer $clean", "UTF-8").replace("+", "%20")
            val sep = if (wsUrl.contains("?")) "&" else "?"
            return "${wsUrl}${sep}client_key=$encoded"
        }

        fun buildAuthPayload(
            token: String,
            languages: List<String>,
            appName: String? = null,
            dictionaryContext: List<String> = emptyList(),
        ): JSONObject = JSONObject().apply {
            put("type", "auth")
            put("access_token", token.removePrefix("Bearer ").trim())
            put("languages", JSONArray(languages))
            val cleanLabels = dictionaryContext.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(20)
            if (!appName.isNullOrBlank() || cleanLabels.isNotEmpty()) {
                put(
                    "context",
                    JSONObject().apply {
                        if (!appName.isNullOrBlank()) {
                            put(
                                "app",
                                JSONObject().apply {
                                    put("name", appName.trim())
                                    put("type", "ai")
                                },
                            )
                        }
                        if (cleanLabels.isNotEmpty()) {
                            put("dictionary_context", JSONArray(cleanLabels))
                        }
                    },
                )
            }
        }
    }

    fun open(wsUrl: String, languages: List<String>, listener: Listener) {
        open(wsUrl, languages, listener as SpeechRecognizer.Listener, null, emptyList())
    }

    override fun open(
        wsUrl: String,
        languages: List<String>,
        listener: SpeechRecognizer.Listener,
        appName: String?,
        dictionaryContext: List<String>,
    ) {
        this.listener = listener
        this.retriedAuth = false
        this.packetsSent.set(0)
        this.committed.set(false)
        this.silenceDetector.reset()
        connect(wsUrl, languages, appName, dictionaryContext)
    }

    private fun connect(
        wsUrl: String,
        languages: List<String>,
        appName: String?,
        dictionaryContext: List<String>,
    ) {
        val token = tokenStore.getToken() ?: ""
        val request = Request.Builder()
            .url(buildClientAuthUrl(wsUrl, token))
            .build()

        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                val authMsg = buildAuthPayload(token, languages, appName, dictionaryContext)
                ws.send(authMsg.toString())
            }

            override fun onMessage(ws: WebSocket, text: String) {
                val json = JSONObject(text)
                if (json.optBoolean("final", false) || json.optString("status") == "final") {
                    val transcript = json.optString("text", "")
                    val lang = if (json.isNull("detected_language")) null else json.optString("detected_language", "")
                    listener?.onFinalTranscript(transcript, lang)
                }
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                if (response?.code == 401 && !retriedAuth) {
                    retriedAuth = true
                    tokenStore.invalidate()
                    listener?.onError("AUTH_RETRY_NEEDED")
                } else {
                    listener?.onError("WS_FAILURE")
                }
            }
        })
    }

    override fun sendPacket(packet: Packetizer.Packet) {
        val bytes = ByteArray(packet.pcm16.size * 2)
        for (i in packet.pcm16.indices) {
            val s = packet.pcm16[i].toInt()
            bytes[i * 2] = (s and 0xFF).toByte()
            bytes[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
        }
        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        val msg = JSONObject().apply {
            put("type", "append")
            put("position", packet.position)
            put("audio", b64)
            put("volume", packet.rmsVolume)
        }
        webSocket?.send(msg.toString())
        val count = packetsSent.incrementAndGet()
        val durationMs = (packet.pcm16.size * 1000L) / 16_000L
        if (silenceDetector.onEnergy(packet.rmsVolume, frameDurationMs = durationMs.coerceAtLeast(20L))) {
            if (committed.compareAndSet(false, true)) {
                commit(count)
                listener?.onAutoCommit(count)
            }
        }
    }

    override fun commit(totalPackets: Int) {
        committed.set(true)
        val msg = JSONObject().apply {
            put("type", "commit")
            put("total_packets", totalPackets)
        }
        webSocket?.send(msg.toString())
    }

    /** Manual "Done" tap target commit. */
    override fun commitNow() {
        if (committed.compareAndSet(false, true)) {
            val total = packetsSent.get()
            commit(total)
            listener?.onAutoCommit(total)
        }
    }

    override fun close() {
        webSocket?.close(1000, "done")
        webSocket = null
    }
}
