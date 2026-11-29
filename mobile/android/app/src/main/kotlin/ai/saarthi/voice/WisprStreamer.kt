package ai.saarthi.voice

import ai.saarthi.net.TokenStore
import java.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * WisprStreamer — OkHttp WebSocket client for Wispr Flow Voice Interface.
 *
 * - Ensures a valid non-expired token (refreshing at >= 80% lifetime or cold start) BEFORE
 *   opening the WebSocket so it never connects with an empty client_key.
 * - Buffers 1.0 s PCM16 packets and pending commit in RAM while minting/connecting/retrying,
 *   and discards buffered audio immediately once the turn ends.
 * - Refreshes token on 401 and retries once; retries transient WS failures up to [maxReconnectRetries].
 * - Enforces [commitTimeoutMs] (default 4 s) result timeout after commit.
 */
class WisprStreamer(
    private val tokenStore: TokenStore,
    private val onRefreshToken: suspend () -> String?,
    private val commitTimeoutMs: Long = 4_000L,
    private val maxReconnectRetries: Int = 1,
    private val reconnectDelayMs: Long = 300L,
    private val wsUrlOverride: (() -> String)? = null,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .readTimeout(10, TimeUnit.SECONDS)
        .connectTimeout(5, TimeUnit.SECONDS)
        .build(),
) {
    interface Listener {
        fun onFinalTranscript(text: String, detectedLanguage: String?)
        fun onError(code: String)
    }

    companion object {
        private const val MAX_BUFFERED_PACKETS = 25

        internal fun buildWsUrl(baseUrl: String, token: String): String {
            val sep = if ('?' in baseUrl) '&' else '?'
            return "${baseUrl}${sep}client_key=$token"
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val generationCounter = AtomicInteger(0)

    private var webSocket: WebSocket? = null
    private var listener: Listener? = null
    private var connectJob: Job? = null
    private var timeoutJob: Job? = null
    private var activeLanguages: List<String> = listOf("en-IN")
    private var baseWsUrl: String = ""

    private var wsOpen = false
    private var closedByUser = false
    private var retriedAuth = false
    private var reconnectAttempts = 0
    private var committed = false
    private var pendingCommitTotalPackets: Int? = null
    private var finalDelivered = false
    private var lastPartialText: String? = null
    private var lastPartialLanguage: String? = null
    private val utterancePackets = mutableListOf<Packetizer.Packet>()

    fun open(wsUrl: String, languages: List<String>, listener: Listener) {
        val gen = generationCounter.incrementAndGet()
        val oldWs: WebSocket?
        synchronized(lock) {
            connectJob?.cancel()
            connectJob = null
            timeoutJob?.cancel()
            timeoutJob = null
            oldWs = webSocket
            webSocket = null

            this.listener = listener
            this.baseWsUrl = wsUrl
            this.activeLanguages = languages
            this.wsOpen = false
            this.closedByUser = false
            this.retriedAuth = false
            this.reconnectAttempts = 0
            this.committed = false
            this.pendingCommitTotalPackets = null
            this.finalDelivered = false
            this.lastPartialText = null
            this.lastPartialLanguage = null
            this.utterancePackets.clear()
        }
        oldWs?.close(1000, "reopen")

        connectJob = scope.launch {
            val token = ensureTokenReady()
            if (isStale(gen)) return@launch
            if (token.isNullOrBlank()) {
                deliverError(gen, "TOKEN_UNAVAILABLE")
                return@launch
            }
            val resolvedUrl = resolveWsUrl(wsUrl)
            connect(gen, resolvedUrl, languages, token)
        }
    }

    private suspend fun ensureTokenReady(): String? {
        if (tokenStore.needsRefresh()) {
            val refreshed = runCatching { onRefreshToken() }.getOrNull()
            if (!refreshed.isNullOrBlank()) {
                if (tokenStore.getToken().isNullOrBlank()) {
                    tokenStore.store(refreshed, System.currentTimeMillis() + 300_000L)
                }
                return refreshed
            }
            // If current token is still present and not actually expired, fall back to it;
            // otherwise refuse rather than sending an empty client_key.
            val existing = tokenStore.getToken()
            return existing?.takeIf { it.isNotBlank() && !isTokenExpired() }
        }
        return tokenStore.getToken()?.takeIf { it.isNotBlank() }
    }

    private fun isTokenExpired(): Boolean {
        // TokenStore.needsRefresh() is true at >=80% and on missing/expired tokens;
        // if token was already invalidated or missing, getToken() is null.
        return tokenStore.getToken().isNullOrBlank()
    }

    private fun resolveWsUrl(fallbackUrl: String): String {
        val candidate = wsUrlOverride?.invoke()?.takeIf { it.isNotBlank() }
        return candidate ?: fallbackUrl
    }

    private fun isStale(gen: Int): Boolean = synchronized(lock) {
        closedByUser || finalDelivered || generationCounter.get() != gen
    }

    private fun connect(gen: Int, wsUrl: String, languages: List<String>, token: String) {
        if (isStale(gen)) return
        if (token.isBlank()) {
            deliverError(gen, "TOKEN_UNAVAILABLE")
            return
        }

        val request = Request.Builder()
            .url(buildWsUrl(wsUrl, token))
            .build()

        val ws = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                val toFlush: List<Packetizer.Packet>
                val pendingCommit: Int?
                synchronized(lock) {
                    if (isStale(gen)) {
                        ws.close(1000, "stale")
                        return
                    }
                    wsOpen = true
                    toFlush = utterancePackets.toList()
                    pendingCommit = pendingCommitTotalPackets
                }

                val authMsg = JSONObject().apply {
                    put("type", "auth")
                    put("access_token", token)
                    put("languages", JSONArray(languages))
                }
                ws.send(authMsg.toString())

                for (pkt in toFlush) {
                    sendAppend(ws, pkt)
                }
                if (pendingCommit != null) {
                    sendCommitMessage(ws, pendingCommit)
                }
            }

            override fun onMessage(ws: WebSocket, text: String) {
                if (isStale(gen)) return
                val json = runCatching { JSONObject(text) }.getOrNull() ?: return
                if (json.optString("status") == "error" || json.has("error")) {
                    deliverError(gen, "WISPR_ERROR")
                    return
                }
                val transcript = json.optString("text", "")
                val lang = if (json.isNull("detected_language")) {
                    null
                } else {
                    json.optString("detected_language", "").takeIf { it.isNotBlank() }
                }
                if (transcript.isNotBlank()) {
                    synchronized(lock) {
                        lastPartialText = transcript
                        lastPartialLanguage = lang
                    }
                }
                if (json.optBoolean("final", false) || json.optString("status") == "final") {
                    deliverTranscript(gen, transcript, lang)
                }
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                val fallbackPartial: Pair<String, String?>?
                val wasCommitted: Boolean
                synchronized(lock) {
                    wsOpen = false
                    if (isStale(gen)) return
                    wasCommitted = committed
                    fallbackPartial = lastPartialText?.let { it to lastPartialLanguage }
                }
                if (wasCommitted && fallbackPartial != null) {
                    deliverTranscript(gen, fallbackPartial.first, fallbackPartial.second)
                } else if (wasCommitted) {
                    deliverError(gen, "WS_FAILURE")
                }
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                val shouldRetryAuth: Boolean
                val shouldReconnect: Boolean
                synchronized(lock) {
                    wsOpen = false
                    if (webSocket === ws) webSocket = null
                    if (isStale(gen)) return
                    shouldRetryAuth = response?.code == 401 && !retriedAuth
                    if (shouldRetryAuth) {
                        retriedAuth = true
                    }
                    shouldReconnect = !shouldRetryAuth && reconnectAttempts < maxReconnectRetries
                    if (shouldReconnect) {
                        reconnectAttempts++
                    }
                }

                if (shouldRetryAuth) {
                    tokenStore.invalidate()
                    connectJob = scope.launch {
                        val refreshed = runCatching { onRefreshToken() }.getOrNull()
                        if (isStale(gen)) return@launch
                        if (!refreshed.isNullOrBlank()) {
                            if (tokenStore.getToken().isNullOrBlank()) {
                                tokenStore.store(refreshed, System.currentTimeMillis() + 300_000L)
                            }
                            connect(gen, resolveWsUrl(wsUrl), languages, refreshed)
                        } else {
                            deliverError(gen, "AUTH_REFRESH_FAILED")
                        }
                    }
                } else if (shouldReconnect) {
                    connectJob = scope.launch {
                        delay(reconnectDelayMs)
                        if (isStale(gen)) return@launch
                        val activeToken = ensureTokenReady()
                        if (isStale(gen)) return@launch
                        if (activeToken.isNullOrBlank()) {
                            deliverError(gen, "TOKEN_UNAVAILABLE")
                        } else {
                            connect(gen, resolveWsUrl(wsUrl), languages, activeToken)
                        }
                    }
                } else {
                    deliverError(gen, "WS_FAILURE")
                }
            }
        })

        synchronized(lock) {
            if (isStale(gen)) {
                ws.close(1000, "stale")
            } else {
                webSocket = ws
            }
        }
    }

    fun sendPacket(packet: Packetizer.Packet) {
        val activeWs: WebSocket?
        synchronized(lock) {
            if (closedByUser || finalDelivered) return
            if (utterancePackets.size < MAX_BUFFERED_PACKETS) {
                utterancePackets.add(packet)
            }
            activeWs = if (wsOpen) webSocket else null
        }
        if (activeWs != null) {
            sendAppend(activeWs, packet)
        }
    }

    fun commit(totalPackets: Int) {
        val activeWs: WebSocket?
        val gen = generationCounter.get()
        synchronized(lock) {
            if (closedByUser || finalDelivered) return
            committed = true
            pendingCommitTotalPackets = totalPackets
            activeWs = if (wsOpen) webSocket else null
        }
        scheduleCommitTimeout(gen)
        if (activeWs != null) {
            sendCommitMessage(activeWs, totalPackets)
        }
    }

    private fun scheduleCommitTimeout(gen: Int) {
        synchronized(lock) {
            timeoutJob?.cancel()
            timeoutJob = scope.launch {
                delay(commitTimeoutMs)
                if (!isStale(gen)) {
                    deliverError(gen, "RESULT_TIMEOUT")
                }
            }
        }
    }

    private fun sendAppend(ws: WebSocket, packet: Packetizer.Packet) {
        val bytes = ByteArray(packet.pcm16.size * 2)
        for (i in packet.pcm16.indices) {
            val s = packet.pcm16[i].toInt()
            bytes[i * 2] = (s and 0xFF).toByte()
            bytes[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
        }
        val b64 = Base64.getEncoder().encodeToString(bytes)
        val msg = JSONObject().apply {
            put("type", "append")
            put("position", packet.position)
            put("audio", b64)
            put("volume", packet.rmsVolume)
        }
        ws.send(msg.toString())
    }

    private fun sendCommitMessage(ws: WebSocket, totalPackets: Int) {
        val msg = JSONObject().apply {
            put("type", "commit")
            put("total_packets", totalPackets)
        }
        ws.send(msg.toString())
    }

    private fun deliverTranscript(gen: Int, text: String, detectedLanguage: String?) {
        val cb: Listener?
        val wsToClose: WebSocket?
        synchronized(lock) {
            if (closedByUser || finalDelivered || generationCounter.get() != gen) return
            finalDelivered = true
            wsOpen = false
            timeoutJob?.cancel()
            timeoutJob = null
            utterancePackets.clear()
            pendingCommitTotalPackets = null
            wsToClose = webSocket
            webSocket = null
            cb = listener
        }
        wsToClose?.close(1000, "done")
        cb?.onFinalTranscript(text, detectedLanguage)
    }

    private fun deliverError(gen: Int, code: String) {
        val cb: Listener?
        val wsToClose: WebSocket?
        synchronized(lock) {
            if (closedByUser || finalDelivered || generationCounter.get() != gen) return
            finalDelivered = true
            wsOpen = false
            timeoutJob?.cancel()
            timeoutJob = null
            utterancePackets.clear()
            pendingCommitTotalPackets = null
            wsToClose = webSocket
            webSocket = null
            cb = listener
        }
        wsToClose?.close(1000, "error")
        cb?.onError(code)
    }

    fun close() {
        generationCounter.incrementAndGet()
        val wsToClose: WebSocket?
        synchronized(lock) {
            closedByUser = true
            wsOpen = false
            connectJob?.cancel()
            connectJob = null
            timeoutJob?.cancel()
            timeoutJob = null
            utterancePackets.clear()
            pendingCommitTotalPackets = null
            wsToClose = webSocket
            webSocket = null
            listener = null
        }
        wsToClose?.close(1000, "done")
    }
}
