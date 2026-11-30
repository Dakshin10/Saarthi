package ai.saarthi.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        assertEquals(ControlGrammar.Command.SHOW_AGAIN, ControlGrammar.match("show me again"))
        assertEquals(ControlGrammar.Command.SHOW_AGAIN, ControlGrammar.match("மீண்டும் காட்டு"))
        assertEquals(ControlGrammar.Command.SHOW_AGAIN, ControlGrammar.match("फिर से दिखाओ"))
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
    fun silenceCommitDetector_commits_after_800ms_silence_following_speech() {
        val detector = SilenceCommitDetector(silenceCommitMs = 800L, energyThreshold = 0.02f, minVoicedMs = 200L)

        // Silence before any speech never commits
        assertFalse(detector.onEnergy(0.001f, frameDurationMs = 200L, nowMs = 1_000L))
        assertFalse(detector.onEnergy(0.001f, frameDurationMs = 800L, nowMs = 2_000L))

        // Speech >= 200 ms detected
        assertFalse(detector.onEnergy(0.15f, frameDurationMs = 300L, nowMs = 2_300L))
        // Silence < 800 ms does not commit yet
        assertFalse(detector.onEnergy(0.005f, frameDurationMs = 500L, nowMs = 2_800L))
        // Silence >= 800 ms triggers auto-commit once
        assertTrue(detector.onEnergy(0.005f, frameDurationMs = 300L, nowMs = 3_100L))
        // Subsequent frames do not double-commit
        assertFalse(detector.onEnergy(0.005f, frameDurationMs = 500L, nowMs = 3_600L))
    }

    @Test
    fun wisprStreamer_client_auth_url_and_context_payload() {
        val url = WisprStreamer.buildClientAuthUrl(
            wsUrl = "wss://platform-api.wisprflow.ai/api/v1/dash/ws",
            token = "tok_123",
        )
        assertEquals("wss://platform-api.wisprflow.ai/api/v1/dash/ws?client_key=Bearer%20tok_123", url)

        val payload = WisprStreamer.buildAuthPayload(
            token = "tok_123",
            languages = listOf("ta", "hi", "en"),
            appName = "WhatsApp",
            dictionaryContext = listOf("Chats", "Font size", "Chats"),
        )
        assertEquals("auth", payload.getString("type"))
        val ctx = payload.getJSONObject("context")
        assertEquals("WhatsApp", ctx.getJSONObject("app").getString("name"))
        assertEquals("ai", ctx.getJSONObject("app").getString("type"))
        assertEquals(2, ctx.getJSONArray("dictionary_context").length())
    }

    @Test
    fun controlGrammar_matches_tamil_hindi_english_quick_replies() {
        assertEquals(ControlGrammar.Command.YES, ControlGrammar.match("aama!"))
        assertEquals(ControlGrammar.Command.YES, ControlGrammar.match("haan"))
        assertEquals(ControlGrammar.Command.YES, ControlGrammar.match("yes"))
        assertEquals(ControlGrammar.Command.NO, ControlGrammar.match("illa"))
        assertEquals(ControlGrammar.Command.NO, ControlGrammar.match("nahin"))
        assertEquals(ControlGrammar.Command.NO, ControlGrammar.match("no"))
        assertEquals(ControlGrammar.Command.REPEAT, ControlGrammar.match("repeat"))
        assertEquals(ControlGrammar.Command.STOP, ControlGrammar.match("stop"))
        assertNull(ControlGrammar.match("open WhatsApp again"))
        assertNull(ControlGrammar.match("no, turn off Wi-Fi"))
        assertNull(ControlGrammar.match("turn off bluetooth"))
    }
}
