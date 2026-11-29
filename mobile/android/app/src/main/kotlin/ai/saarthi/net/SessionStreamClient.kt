package ai.saarthi.net

import ai.saarthi.net.model.StreamMessageDto
import ai.saarthi.screen.RedactedSnapshot
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min

/**
 * Persistent WebSocket client for /v1/sessions/{id}/stream with exponential backoff resume.
 *
 * Invariant G3: only accepts RedactedSnapshot for screen payloads.
 */
class SessionStreamClient(
    private val baseUrl: String,
    private val sessionId: String,
    private val jwtProvider: () -> String?,
    private val onMessage: (StreamMessageDto) -> Unit,
    private val onConnectionState: ((Boolean) -> Unit)? = null,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build(),
    private val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor(),
) {
    private val seqCounter = AtomicInteger(0)
    private val lastAckSeq = AtomicInteger(0)
    private val reconnectAttempt = AtomicInteger(0)
    private val closed = AtomicBoolean(false)
    private val connected = AtomicBoolean(false)

    @Volatile
    private var webSocket: WebSocket? = null

    @Volatile
    private var lastSentSnapshot: RedactedSnapshot? = null

    companion object {
        const val INITIAL_BACKOFF_MS = 500L
        const val MAX_BACKOFF_MS = 15_000L

        fun computeBackoffMs(attempt: Int, baseMs: Long = INITIAL_BACKOFF_MS, maxMs: Long = MAX_BACKOFF_MS): Long {
            val exp = attempt.coerceIn(0, 10)
            val delay = baseMs shl exp
            return min(delay, maxMs)
        }

        fun buildStreamUrl(baseUrl: String, sessionId: String, resume: Boolean, lastAckSeq: Int): String {
            val trimmed = baseUrl.trimEnd('/')
            val wsBase = when {
                trimmed.startsWith("https://") -> "wss://" + trimmed.removePrefix("https://")
                trimmed.startsWith("http://") -> "ws://" + trimmed.removePrefix("http://")
                else -> trimmed
            }
            return "$wsBase/v1/sessions/$sessionId/stream?resume=$resume&last_ack_seq=$lastAckSeq"
        }
    }

    fun isConnected(): Boolean = connected.get()

    fun connect(resume: Boolean = false) {
        if (closed.get()) return
        openSocket(resume = resume)
    }

    private fun openSocket(resume: Boolean) {
        if (closed.get()) return
        val url = buildStreamUrl(baseUrl, sessionId, resume = resume, lastAckSeq = lastAckSeq.get())
        val reqBuilder = Request.Builder().url(url)
        jwtProvider()?.let { reqBuilder.addHeader("Authorization", "Bearer $it") }

        webSocket = client.newWebSocket(
            reqBuilder.build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    connected.set(true)
                    reconnectAttempt.set(0)
                    onConnectionState?.invoke(true)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val obj = runCatching { JSONObject(text) }.getOrNull() ?: return
                    val msg = runCatching { StreamMessageDto.fromJson(obj) }.getOrNull() ?: return
                    if (msg is StreamMessageDto.Ack) {
                        lastAckSeq.updateAndGet { cur -> maxOf(cur, msg.ackSeq) }
                    } else if (msg is StreamMessageDto.Error && msg.code == "SNAPSHOT_RESYNC_REQUIRED") {
                        lastSentSnapshot = null
                    }
                    onMessage(msg)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    handleDisconnect(code)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    handleDisconnect(1006)
                }
            },
        )
    }

    private fun handleDisconnect(code: Int) {
        connected.set(false)
        onConnectionState?.invoke(false)
        if (closed.get() || code == 4401 || code == 4404) return

        val attempt = reconnectAttempt.getAndIncrement()
        val delayMs = computeBackoffMs(attempt)
        lastSentSnapshot = null // Ensure fresh snapshot after reconnect if state drifted
        scheduler.schedule({ openSocket(resume = true) }, delayMs, TimeUnit.MILLISECONDS)
    }

    fun sendUtterance(
        text: String,
        detectedLanguage: String? = null,
        sttProvider: String? = "wispr",
        sttLatencyMs: Int? = null,
        audioSeconds: Double = 0.0,
        screen: RedactedSnapshot? = null,
    ): Boolean {
        val seq = seqCounter.incrementAndGet()
        val msg = StreamMessageDto.Utterance(
            seq = seq,
            text = text,
            detectedLanguage = detectedLanguage,
            sttProvider = sttProvider,
            sttLatencyMs = sttLatencyMs,
            audioSeconds = audioSeconds,
            screen = screen?.let(ScreenDiffBuilder::toSnapshotDto),
        )
        if (screen != null) lastSentSnapshot = screen
        return sendJson(msg.toJson())
    }

    /**
     * Sends full redacted screen_snapshot on screen change, or compact screen_diff on content updates.
     */
    fun sendScreenUpdate(snapshot: RedactedSnapshot, stepId: String? = null): Boolean {
        val seq = seqCounter.incrementAndGet()
        val diff = ScreenDiffBuilder.computeDiffOrNull(lastSentSnapshot, snapshot)
        val ok = if (diff != null) {
            sendJson(StreamMessageDto.ScreenDiffMsg(seq = seq, diff = diff, stepId = stepId).toJson())
        } else {
            sendJson(
                StreamMessageDto.ScreenSnapshotMsg(
                    seq = seq,
                    screen = ScreenDiffBuilder.toSnapshotDto(snapshot),
                    stepId = stepId,
                ).toJson(),
            )
        }
        if (ok) {
            lastSentSnapshot = snapshot
        }
        return ok
    }

    fun sendTapObserved(
        stepId: String? = null,
        elementId: String? = null,
        screenSignature: String? = null,
        snapshotId: String? = null,
    ): Boolean {
        val seq = seqCounter.incrementAndGet()
        return sendJson(
            StreamMessageDto.TapObserved(
                seq = seq,
                stepId = stepId,
                elementId = elementId,
                screenSignature = screenSignature,
                snapshotId = snapshotId,
            ).toJson(),
        )
    }

    private fun sendJson(obj: JSONObject): Boolean {
        val ws = webSocket ?: return false
        return ws.send(obj.toString())
    }

    fun close() {
        closed.set(true)
        connected.set(false)
        webSocket?.close(1000, "session_ended")
        webSocket = null
        scheduler.shutdownNow()
    }
}
