package ai.saarthi.voice

import ai.saarthi.net.TokenStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class VoicePipelineTest {

    @Test
    fun packetizer_produces_exact_16000_samples_and_pads_last() {
        val p = Packetizer()
        val frame = ShortArray(320) { 1000 }
        val emitted = mutableListOf<Packetizer.Packet>()
        repeat(49) { emitted.addAll(p.pushFrame(frame)) }
        assertEquals(0, emitted.size)

        emitted.addAll(p.pushFrame(frame)) // 50th frame = 16000 samples
        assertEquals(1, emitted.size)
        assertEquals(16_000, emitted[0].pcm16.size)
        assertTrue(emitted[0].rmsVolume in 0f..1f)

        // Push 10 frames and flush -> padded to 16000
        repeat(10) { p.pushFrame(frame) }
        val flushed = p.flush()
        assertNotNull(flushed)
        assertEquals(16_000, flushed!!.pcm16.size)
        assertEquals(0.toShort(), flushed.pcm16[15_999])
    }

    @Test
    fun vad_handles_accidental_tap_late_start_and_20s_cap() {
        val vad = Vad()
        val silent = ShortArray(320) { 0 }
        val voiced = ShortArray(320) { 8000 }

        // 1. Late start: reprompt at 6s, stop at 12s
        vad.reset(0L)
        assertEquals(Vad.Action.CONTINUE, vad.onFrame(silent, 5_900L))
        assertEquals(Vad.Action.REPROMPT_NO_SPEECH, vad.onFrame(silent, 6_000L))
        assertEquals(Vad.Action.STOP_NO_SPEECH, vad.onFrame(silent, 12_000L))

        // 2. Accidental tap (< 300ms voiced then silence >= 1.4s)
        vad.reset(0L)
        repeat(5) { vad.onFrame(voiced, (it + 1) * 20L) } // 100ms voiced
        assertEquals(Vad.Action.ACCIDENTAL_TAP, vad.onFrame(silent, 1_600L))

        // 3. Valid utterance -> COMMIT after 1.4s silence
        vad.reset(0L)
        repeat(20) { vad.onFrame(voiced, (it + 1) * 20L) } // 400ms voiced
        assertEquals(Vad.Action.COMMIT, vad.onFrame(silent, 2_000L))

        // 4. 20s max cap
        vad.reset(0L)
        repeat(20) { vad.onFrame(voiced, (it + 1) * 20L) }
        assertEquals(Vad.Action.COMMIT, vad.onFrame(voiced, 20_000L))
    }

    @Test
    fun controlGrammar_matches_short_commands_and_rejects_long_sentences() {
        assertEquals(ControlGrammar.Command.YES, ControlGrammar.match("Aama"))
        assertEquals(ControlGrammar.Command.STOP, ControlGrammar.match("stop"))
        assertNull(ControlGrammar.match("no, I meant Instagram"))
        assertNull(ControlGrammar.match("please repeat that one more time for me"))
    }

    @Test
    fun fallbackRecognizer_is_wispr_only_and_recommends_typed_input_after_failures() {
        val fb = FallbackRecognizer(circuitBreakMs = 300_000L, maxConsecutiveFailures = 2)
        assertEquals(FallbackRecognizer.Tier.WISPR_WS, fb.currentTier(0L))
        assertEquals(FallbackRecognizer.Tier.WISPR_RETRY, fb.recordWisprFailure(100L))
        assertEquals(FallbackRecognizer.Tier.TYPED_INPUT, fb.recordWisprFailure(200L))
        assertEquals(FallbackRecognizer.Tier.TYPED_INPUT, fb.currentTier(10_000L))
        assertEquals(FallbackRecognizer.Tier.WISPR_WS, fb.currentTier(301_000L))
        assertEquals(FallbackRecognizer.Tier.TYPED_INPUT, fb.currentTier(301_000L, networkAvailable = false))

        // Manual retry resets cooldown cleanly
        fb.recordWisprFailure(301_000L)
        fb.recordWisprFailure(301_100L)
        assertEquals(FallbackRecognizer.Tier.TYPED_INPUT, fb.currentTier(301_200L))
        fb.resetForManualRetry()
        assertEquals(FallbackRecognizer.Tier.WISPR_WS, fb.currentTier(301_200L))
    }

    @Test
    fun fallbackRecognizer_never_auto_switches_and_only_runs_android_speech_when_opted_in() {
        var adapterStarts = 0
        var adapterCancelled = false
        var shouldFail = false
        var available = true
        val fakeAdapter = object : FallbackRecognizer.AndroidSpeechAdapter {
            override fun isAvailable(context: android.content.Context): Boolean = available
            override fun start(
                context: android.content.Context,
                languageTag: String,
                onResult: (String) -> Unit,
                onError: (String) -> Unit,
            ) {
                adapterStarts++
                if (shouldFail) {
                    onError("ANDROID_SPEECH_FAILED")
                } else {
                    onResult("stop")
                }
            }
            override fun cancel() {
                adapterCancelled = true
            }
        }

        val fb = FallbackRecognizer(speechAdapter = fakeAdapter)
        // Wispr failures alone must NEVER invoke AndroidSpeechAdapter automatically
        fb.recordWisprFailure(100L)
        fb.recordWisprFailure(200L)
        assertEquals(0, adapterStarts)

        val coord = ai.saarthi.session.SessionCoordinator().apply { startSession("s_fallback") }
        val router = VoiceTurnRouter(coord)
        val turn = router.beginListening(VoiceTurnRouter.PROVIDER_ANDROID_SPEECH)
        var outcome: VoiceTurnRouter.Outcome? = null

        val fakeContext = java.lang.reflect.Proxy.newProxyInstance(
            android.content.Context::class.java.classLoader,
            arrayOf(android.content.Context::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getPackageName" -> "ai.saarthi"
                else -> null
            }
        } as android.content.Context

        // Explicit opt-in invokes AndroidSpeechAdapter and preserves provider + ControlGrammar
        fb.startAndroidSpeechFallback(
            context = fakeContext,
            languageTag = "ta-IN",
            onResult = { text -> outcome = router.onTranscript(turn, text, "ta") },
            onError = { code -> outcome = router.onError(turn, code) },
        )
        assertEquals(1, adapterStarts)
        assertTrue(outcome is VoiceTurnRouter.Outcome.Command)
        val cmdOutcome = outcome as VoiceTurnRouter.Outcome.Command
        assertEquals(ControlGrammar.Command.STOP, cmdOutcome.command)
        assertEquals(VoiceTurnRouter.PROVIDER_ANDROID_SPEECH, cmdOutcome.provider)

        // Android Speech unavailable -> emits ANDROID_SPEECH_UNAVAILABLE with provider="android_speech"
        available = false
        val errTurn = router.beginListening(VoiceTurnRouter.PROVIDER_ANDROID_SPEECH)
        fb.startAndroidSpeechFallback(
            context = fakeContext,
            languageTag = "en-IN",
            onResult = { text -> outcome = router.onTranscript(errTurn, text, "en") },
            onError = { code -> outcome = router.onError(errTurn, code) },
        )
        assertTrue(outcome is VoiceTurnRouter.Outcome.Error)
        val unavail = outcome as VoiceTurnRouter.Outcome.Error
        assertEquals("ANDROID_SPEECH_UNAVAILABLE", unavail.code)
        assertEquals(VoiceTurnRouter.PROVIDER_ANDROID_SPEECH, unavail.provider)

        // Android Speech failure -> emits ANDROID_SPEECH_FAILED cleanly
        available = true
        shouldFail = true
        val failTurn = router.beginListening(VoiceTurnRouter.PROVIDER_ANDROID_SPEECH)
        fb.startAndroidSpeechFallback(
            context = fakeContext,
            languageTag = "hi-IN",
            onResult = { text -> outcome = router.onTranscript(failTurn, text, "hi") },
            onError = { code -> outcome = router.onError(failTurn, code) },
        )
        assertTrue(outcome is VoiceTurnRouter.Outcome.Error)
        assertEquals("ANDROID_SPEECH_FAILED", (outcome as VoiceTurnRouter.Outcome.Error).code)

        fb.cancelAndroidSpeech()
        assertTrue(adapterCancelled)
    }

    @Test
    fun backendClient_includes_stt_provider_in_utterance_payload() {
        val client = ai.saarthi.net.BackendClient("https://api.example.com", TokenStore())
        val payload = client.buildEventPayload(
            eventSeq = 1,
            eventType = "UTTERANCE",
            transcript = "WhatsApp font size",
            sttProvider = VoiceTurnRouter.PROVIDER_ANDROID_SPEECH,
        )
        assertEquals("android_speech", payload.getJSONObject("utterance").getString("stt_provider"))
    }

    @Test
    fun voiceTurnRouter_drops_stale_turn_transcripts_and_routes_control_commands() {
        val coord = ai.saarthi.session.SessionCoordinator()
        coord.startSession("s_voice")
        val router = VoiceTurnRouter(coord)

        val t1 = router.beginListening()
        assertEquals(VoiceTurnRouter.VoiceState.LISTENING, router.state)

        // User taps mic again -> new turn t2 supersedes t1
        val t2 = router.beginListening()
        val stale = router.onTranscript(t1, "open settings", "en")
        assertTrue(stale is VoiceTurnRouter.Outcome.IgnoredStaleTurn)
        assertEquals(VoiceTurnRouter.VoiceState.LISTENING, router.state)

        // Control command on active turn t2
        assertTrue(router.markThinking(t2))
        val cmdOutcome = router.onTranscript(t2, "stop", "en")
        assertTrue(cmdOutcome is VoiceTurnRouter.Outcome.Command)
        assertEquals(ControlGrammar.Command.STOP, (cmdOutcome as VoiceTurnRouter.Outcome.Command).command)

        // Normal utterance on fresh turn t3
        val t3 = router.beginListening()
        val utt = router.onTranscript(t3, "Increase WhatsApp font size", "en")
        assertTrue(utt is VoiceTurnRouter.Outcome.Utterance)
        assertEquals("Increase WhatsApp font size", (utt as VoiceTurnRouter.Outcome.Utterance).text)
    }

    @Test
    fun tokenStore_refreshes_at_80_percent_and_persists_deviceJwt() {
        var persisted: String? = null
        val store = TokenStore(object : TokenStore.JwtPersistence {
            override fun load(): String? = persisted
            override fun save(jwt: String) { persisted = jwt }
            override fun clear() { persisted = null }
        })

        store.store("wispr_tok", expiresAtMs = 11_000L, issuedAtMs = 1_000L)
        assertTrue(store.hasValidToken(nowMs = 8_999L))
        assertTrue(!store.needsRefresh(nowMs = 8_999L))

        // At 80% elapsed (9_000ms), refresh is required
        assertTrue(store.needsRefresh(nowMs = 9_000L))
        assertTrue(!store.hasValidToken(nowMs = 9_000L))

        store.setDeviceJwt("jwt_abc")
        assertEquals("jwt_abc", persisted)
        assertEquals("jwt_abc", store.getDeviceJwt())
        store.clearDeviceJwt()
        assertNull(persisted)
    }

    @Test
    fun backendClient_parses_voice_token_iso_expires_at_and_ws_url() {
        val client = ai.saarthi.net.BackendClient("https://api.example.com", TokenStore())
        val raw = """
            {
              "token": "wt_123",
              "ws_url": "wss://platform-api.wisprflow.ai/api/v1/dash/client_ws",
              "expires_at": "2026-11-29T12:00:00Z"
            }
        """.trimIndent()
        val parsed = client.parseVoiceTokenResponse(raw, nowMs = 0L)
        assertNotNull(parsed)
        assertEquals("wt_123", parsed!!.token)
        assertEquals("wss://platform-api.wisprflow.ai/api/v1/dash/client_ws", parsed.wsUrl)
        assertEquals(java.time.Instant.parse("2026-11-29T12:00:00Z").toEpochMilli(), parsed.expiresAtMs)
    }

    @Test
    fun wisprStreamer_mints_token_before_opening_socket_and_delivers_transcript() {
        val seenPaths = CopyOnWriteArrayList<String>()
        val seenMessages = CopyOnWriteArrayList<String>()
        val server = LocalFakeWisprServer(
            onRequestPath = { path -> seenPaths.add(path) },
            onClientText = { msg, reply ->
                seenMessages.add(msg)
                if (msg.contains("\"commit\"")) {
                    reply("""{"status":"final","final":true,"text":"increase whatsapp font size","detected_language":"en"}""")
                }
            },
        )
        server.start()
        try {
            val store = TokenStore() // cold start: token is null
            var mintCount = 0
            val streamer = WisprStreamer(
                tokenStore = store,
                onRefreshToken = {
                    mintCount++
                    store.store("minted_cold_tok", System.currentTimeMillis() + 60_000L)
                    "minted_cold_tok"
                },
            )
            val latch = CountDownLatch(1)
            var resultText: String? = null
            var resultLang: String? = null
            var resultError: String? = null

            streamer.open("ws://127.0.0.1:${server.port}/ws", listOf("en-IN"), object : WisprStreamer.Listener {
                override fun onFinalTranscript(text: String, detectedLanguage: String?) {
                    resultText = text
                    resultLang = detectedLanguage
                    latch.countDown()
                }
                override fun onError(code: String) {
                    resultError = code
                    latch.countDown()
                }
            })
            // Push packet and commit immediately while token mint + WS handshake are in flight
            streamer.sendPacket(Packetizer.Packet(0, ShortArray(16_000) { 500 }, 0.2f))
            streamer.commit(1)

            assertTrue(latch.await(5, TimeUnit.SECONDS))
            assertNull(resultError)
            assertEquals(1, mintCount)
            assertEquals("increase whatsapp font size", resultText)
            assertEquals("en", resultLang)
            assertTrue(seenPaths.any { it.contains("client_key=minted_cold_tok") })
            assertTrue(seenMessages.any { it.contains("\"type\":\"auth\"") })
            assertTrue(seenMessages.any { it.contains("\"type\":\"append\"") })
            assertTrue(seenMessages.any { it.contains("\"total_packets\":1") })
        } finally {
            server.stop()
        }
    }

    @Test
    fun wisprStreamer_refreshes_on_401_and_retries_without_losing_audio() {
        val attempt = AtomicInteger(0)
        val seenPaths = CopyOnWriteArrayList<String>()
        val server = LocalFakeWisprServer(
            shouldRejectHttp = { _ -> attempt.incrementAndGet() == 1 },
            onRequestPath = { path -> seenPaths.add(path) },
            onClientText = { msg, reply ->
                if (msg.contains("\"commit\"")) {
                    reply("""{"status":"final","final":true,"text":"WhatsApp font","detected_language":"en"}""")
                }
            },
        )
        server.start()
        try {
            val now = System.currentTimeMillis()
            val store = TokenStore().apply {
                store("stale_tok", expiresAtMs = now + 100_000L, issuedAtMs = now)
            }
            var refreshedCalls = 0
            val streamer = WisprStreamer(
                tokenStore = store,
                onRefreshToken = {
                    refreshedCalls++
                    store.store("fresh_tok_2", System.currentTimeMillis() + 100_000L)
                    "fresh_tok_2"
                },
                maxReconnectRetries = 0,
            )
            val latch = CountDownLatch(1)
            var gotText: String? = null
            streamer.open("ws://127.0.0.1:${server.port}/ws", listOf("en-IN"), object : WisprStreamer.Listener {
                override fun onFinalTranscript(text: String, detectedLanguage: String?) {
                    gotText = text
                    latch.countDown()
                }
                override fun onError(code: String) {
                    latch.countDown()
                }
            })
            streamer.sendPacket(Packetizer.Packet(0, ShortArray(16_000) { 250 }, 0.1f))
            streamer.commit(1)

            assertTrue(latch.await(5, TimeUnit.SECONDS))
            assertEquals(1, refreshedCalls)
            assertEquals("WhatsApp font", gotText)
            assertTrue(seenPaths.any { it.contains("client_key=stale_tok") })
            assertTrue(seenPaths.any { it.contains("client_key=fresh_tok_2") })
        } finally {
            server.stop()
        }
    }

    @Test
    fun wisprStreamer_reports_token_unavailable_without_opening_empty_socket_and_enforces_timeout() {
        val seenPaths = CopyOnWriteArrayList<String>()
        val server = LocalFakeWisprServer(
            onRequestPath = { path -> seenPaths.add(path) },
            onClientText = { _, _ -> /* Never respond after commit -> triggers RESULT_TIMEOUT */ },
        )
        server.start()
        try {
            // 1. Null token + failed mint -> emits TOKEN_UNAVAILABLE and never hits server
            val emptyStore = TokenStore()
            val noTokenStreamer = WisprStreamer(emptyStore, onRefreshToken = { null })
            val errLatch = CountDownLatch(1)
            var errCode: String? = null
            noTokenStreamer.open("ws://127.0.0.1:${server.port}/ws", listOf("en-IN"), object : WisprStreamer.Listener {
                override fun onFinalTranscript(text: String, detectedLanguage: String?) {}
                override fun onError(code: String) {
                    errCode = code
                    errLatch.countDown()
                }
            })
            assertTrue(errLatch.await(3, TimeUnit.SECONDS))
            assertEquals("TOKEN_UNAVAILABLE", errCode)
            assertEquals(0, seenPaths.size)

            // 2. Valid token + commit without server reply -> emits RESULT_TIMEOUT
            val now = System.currentTimeMillis()
            val validStore = TokenStore().apply { store("tok_timeout", now + 60_000L, now) }
            val timeoutStreamer = WisprStreamer(
                tokenStore = validStore,
                onRefreshToken = { "tok_timeout" },
                commitTimeoutMs = 250L,
            )
            val timeoutLatch = CountDownLatch(1)
            var timeoutErr: String? = null
            timeoutStreamer.open("ws://127.0.0.1:${server.port}/ws", listOf("en-IN"), object : WisprStreamer.Listener {
                override fun onFinalTranscript(text: String, detectedLanguage: String?) {}
                override fun onError(code: String) {
                    timeoutErr = code
                    timeoutLatch.countDown()
                }
            })
            timeoutStreamer.commit(0)
            assertTrue(timeoutLatch.await(3, TimeUnit.SECONDS))
            assertEquals("RESULT_TIMEOUT", timeoutErr)
        } finally {
            server.stop()
        }
    }

    /** Minimal dependency-free RFC 6455 test server over localhost TCP. */
    private class LocalFakeWisprServer(
        private val shouldRejectHttp: (String) -> Boolean = { false },
        private val onRequestPath: (String) -> Unit = {},
        private val onClientText: (String, (String) -> Unit) -> Unit = { _, _ -> },
    ) {
        private val socket = ServerSocket(0)
        val port: Int get() = socket.localPort
        @Volatile private var running = true
        private var acceptThread: Thread? = null

        fun start() {
            acceptThread = thread(isDaemon = true) {
                while (running) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: break
                    thread(isDaemon = true) { handleClient(client) }
                }
            }
        }

        fun stop() {
            running = false
            runCatching { socket.close() }
        }

        private fun handleClient(client: java.net.Socket) {
            client.use { sock ->
                val input = sock.getInputStream()
                val out = sock.getOutputStream()
                val reqLines = mutableListOf<String>()
                while (true) {
                    val line = readLine(input) ?: return
                    if (line.isEmpty()) break
                    reqLines.add(line)
                }
                val requestLine = reqLines.firstOrNull() ?: return
                val path = requestLine.split(" ").getOrNull(1) ?: "/"
                onRequestPath(path)

                if (shouldRejectHttp(path)) {
                    out.write("HTTP/1.1 401 Unauthorized\r\nContent-Length: 0\r\n\r\n".toByteArray())
                    out.flush()
                    return
                }

                val keyHeader = reqLines.firstOrNull { it.startsWith("Sec-WebSocket-Key:", ignoreCase = true) }
                    ?.substringAfter(":")?.trim() ?: return
                val acceptBytes = MessageDigest.getInstance("SHA-1")
                    .digest((keyHeader + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray())
                val accept = Base64.getEncoder().encodeToString(acceptBytes)

                out.write(
                    (
                        "HTTP/1.1 101 Switching Protocols\r\n" +
                            "Upgrade: websocket\r\n" +
                            "Connection: Upgrade\r\n" +
                            "Sec-WebSocket-Accept: $accept\r\n\r\n"
                        ).toByteArray()
                )
                out.flush()

                while (running) {
                    val msg = readWsTextFrame(input) ?: break
                    onClientText(msg) { replyText ->
                        writeWsTextFrame(out, replyText)
                    }
                }
            }
        }

        private fun readLine(input: InputStream): String? {
            val sb = StringBuilder()
            while (true) {
                val b = input.read()
                if (b == -1) return null
                if (b == '\n'.code) {
                    if (sb.isNotEmpty() && sb.last() == '\r') sb.deleteCharAt(sb.length - 1)
                    return sb.toString()
                }
                sb.append(b.toChar())
            }
        }

        private fun readWsTextFrame(input: InputStream): String? {
            val b0 = input.read()
            val b1 = input.read()
            if (b0 < 0 || b1 < 0) return null
            val opcode = b0 and 0x0F
            if (opcode == 0x8) return null // close frame
            val masked = (b1 and 0x80) != 0
            var len = (b1 and 0x7F).toLong()
            if (len == 126L) {
                len = (((input.read() and 0xFF) shl 8) or (input.read() and 0xFF)).toLong()
            } else if (len == 127L) {
                len = 0
                repeat(8) { len = (len shl 8) or (input.read().toLong() and 0xFF) }
            }
            val mask = if (masked) ByteArray(4) { input.read().toByte() } else null
            val payload = ByteArray(len.toInt())
            var read = 0
            while (read < payload.size) {
                val n = input.read(payload, read, payload.size - read)
                if (n < 0) return null
                read += n
            }
            if (mask != null) {
                for (i in payload.indices) {
                    payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
                }
            }
            return String(payload, Charsets.UTF_8)
        }

        private fun writeWsTextFrame(out: java.io.OutputStream, text: String) {
            val data = text.toByteArray(Charsets.UTF_8)
            out.write(0x81) // FIN + text
            if (data.size < 126) {
                out.write(data.size)
            } else {
                out.write(126)
                out.write((data.size shr 8) and 0xFF)
                out.write(data.size and 0xFF)
            }
            out.write(data)
            out.flush()
        }
    }
}
