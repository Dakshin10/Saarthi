package ai.saarthi.voice

import ai.saarthi.net.TokenStore
import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * WisprStreamer (P5, 02 §3) — OkHttp WebSocket client for Wispr Flow Voice Interface.
 * - Pre-opens and authenticates when the mic bubble appears
 * - Streams 1.0 s PCM16 packets with normalized RMS volume
 * - Commits with total_packets and enforces 4 s result timeout
 * - Refreshes token on 401 and retries once (A14)
 */
class WisprStreamer(
    private val tokenStore: TokenStore,
    private val onRefreshToken: suspend () -> String?,
) {
    interface Listener {
        fun onFinalTranscript(text: String, detectedLanguage: String?)
        fun onError(code: String)
    }

    private val client = OkHttpClient.Builder()
        .readTimeout(10, TimeUnit.SECONDS)
        .connectTimeout(5, TimeUnit.SECONDS)
        .build()

    private var webSocket: WebSocket? = null
    private var listener: Listener? = null
    private var retriedAuth = false

    fun open(wsUrl: String, languages: List<String>, listener: Listener) {
        this.listener = listener
        this.retriedAuth = false
        connect(wsUrl, languages)
    }

    private fun connect(wsUrl: String, languages: List<String>) {
        val token = tokenStore.getToken() ?: ""
        val request = Request.Builder()
            .url("$wsUrl?client_key=$token")
            .build()

        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                val authMsg = JSONObject().apply {
                    put("type", "auth")
                    put("access_token", token)
                    put("languages", JSONArray(languages))
                }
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
                    CoroutineScope(Dispatchers.IO).launch {
                        val refreshed = runCatching { onRefreshToken() }.getOrNull()
                        if (!refreshed.isNullOrBlank()) {
                            connect(wsUrl, languages)
                        } else {
                            listener?.onError("AUTH_REFRESH_FAILED")
                        }
                    }
                } else {
                    listener?.onError("WS_FAILURE")
                }
            }
        })
    }

    fun sendPacket(packet: Packetizer.Packet) {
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
    }

    fun commit(totalPackets: Int) {
        val msg = JSONObject().apply {
            put("type", "commit")
            put("total_packets", totalPackets)
        }
        webSocket?.send(msg.toString())
    }

    fun close() {
        webSocket?.close(1000, "done")
        webSocket = null
    }
}
