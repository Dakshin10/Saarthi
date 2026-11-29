package ai.saarthi.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
    fun fallbackRecognizer_trips_circuit_breaker_after_two_errors() {
        val fb = FallbackRecognizer(circuitBreakMs = 300_000L)
        assertEquals(FallbackRecognizer.Tier.L1_WISPR_WS, fb.currentTier(0L))
        assertEquals(FallbackRecognizer.Tier.L2_WISPR_REST, fb.recordWisprFailure(100L))
        assertEquals(FallbackRecognizer.Tier.L3_ANDROID_STT, fb.recordWisprFailure(200L))
        assertEquals(FallbackRecognizer.Tier.L3_ANDROID_STT, fb.currentTier(10_000L))
        assertEquals(FallbackRecognizer.Tier.L1_WISPR_WS, fb.currentTier(301_000L))
        assertEquals(FallbackRecognizer.Tier.L4_TYPED_INPUT, fb.currentTier(301_000L, networkAvailable = false))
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
        val store = ai.saarthi.net.TokenStore(object : ai.saarthi.net.TokenStore.JwtPersistence {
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
    fun fallbackRecognizer_encodes_valid_wav_for_l2_rest() {
        val fb = FallbackRecognizer()
        val wav = fb.encodePcm16AsWav(ShortArray(160) { 100 }, 16_000)
        assertEquals(44 + 320, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
    }

    @Test
    fun backendClient_parses_voice_token_iso_expires_at_and_ws_url() {
        val client = ai.saarthi.net.BackendClient("https://api.example.com", ai.saarthi.net.TokenStore())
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
}
