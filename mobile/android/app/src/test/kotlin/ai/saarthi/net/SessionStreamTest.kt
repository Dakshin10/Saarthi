package ai.saarthi.net

import ai.saarthi.net.model.StreamMessageDto
import ai.saarthi.screen.RedactedElement
import ai.saarthi.screen.RedactedSnapshot
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionStreamTest {

    private fun sampleSnap(
        id: String,
        pkg: String = "com.whatsapp",
        sig: String = "sig_chats",
        label: String = "Font size",
    ): RedactedSnapshot = RedactedSnapshot(
        snapshotId = id,
        packageName = pkg,
        windowClass = "com.whatsapp.SettingsChats",
        elements = listOf(
            RedactedElement(
                id = "e0",
                text = label,
                contentDesc = null,
                viewId = "com.whatsapp:id/font_size",
                role = "link_or_row",
                boundsNorm = listOf(0.05f, 0.30f, 0.95f, 0.38f),
                region = "middle_center",
                clickable = true,
                visible = true,
            ),
        ),
        truncated = false,
        imeVisible = false,
        uiLocaleGuess = "en",
        signature = sig,
    )

    @Test
    fun diff_builder_returns_null_on_screen_change_and_diff_on_content_update() {
        val s1 = sampleSnap("snap_1", sig = "sig_chats", label = "Font size")
        assertNull(ScreenDiffBuilder.computeDiffOrNull(null, s1))

        // Screen signature changed -> must send full screen_snapshot (diff = null)
        val sOther = sampleSnap("snap_2", sig = "sig_dialog", label = "Large")
        assertNull(ScreenDiffBuilder.computeDiffOrNull(s1, sOther))

        // Same package + signature, element text updated -> compact diff
        val sUpdated = sampleSnap("snap_3", sig = "sig_chats", label = "Font size (Large)")
        val diff = ScreenDiffBuilder.computeDiffOrNull(s1, sUpdated)
        assertNotNull(diff)
        assertEquals("snap_1", diff!!.baseSnapshotId)
        assertEquals("snap_3", diff.snapshotId)
        assertEquals(0, diff.added.size)
        assertEquals(1, diff.updated.size)
        assertEquals("Font size (Large)", diff.updated[0].text)
        assertTrue(diff.removedIds.isEmpty())
    }

    @Test
    fun stream_client_exponential_backoff_and_resume_url() {
        assertEquals(500L, SessionStreamClient.computeBackoffMs(0))
        assertEquals(1000L, SessionStreamClient.computeBackoffMs(1))
        assertEquals(2000L, SessionStreamClient.computeBackoffMs(2))
        assertEquals(15_000L, SessionStreamClient.computeBackoffMs(10))

        val wsUrl = SessionStreamClient.buildStreamUrl(
            baseUrl = "https://saarthi-mumbai.example.run.app/",
            sessionId = "sess_abc123",
            resume = true,
            lastAckSeq = 7,
        )
        assertEquals(
            "wss://saarthi-mumbai.example.run.app/v1/sessions/sess_abc123/stream?resume=true&last_ack_seq=7",
            wsUrl,
        )

        val localWsUrl = BackendConfig.deriveWsUrl(
            baseUrl = "http://localhost:8010",
            sessionId = "sess_local",
            resume = false,
            lastAckSeq = 0,
        )
        assertEquals(
            "ws://localhost:8010/v1/sessions/sess_local/stream?resume=false&last_ack_seq=0",
            localWsUrl,
        )
    }

    @Test
    fun backend_config_acts_as_single_source_of_truth() {
        BackendConfig.clear()
        assertNull(BackendConfig.baseUrl)
        BackendConfig.set("http://localhost:8010/")
        assertEquals("http://localhost:8010", BackendConfig.baseUrl)
        BackendConfig.clear()
    }

    @Test
    fun stream_message_dto_parses_ack_halt_speak_and_error() {
        val ack = StreamMessageDto.fromJson(
            JSONObject("""{"type":"ack","seq":2,"ack_seq":2,"resumed":true,"session_id":"sess_1"}""")
        ) as StreamMessageDto.Ack
        assertTrue(ack.resumed)
        assertEquals(2, ack.ackSeq)

        val halt = StreamMessageDto.fromJson(
            JSONObject("""{"type":"halt","seq":3,"reason":"upi_app","speech_text":"Stop","caption_text":"Sensitive screen"}""")
        ) as StreamMessageDto.Halt
        assertEquals("upi_app", halt.reason)

        val speak = StreamMessageDto.fromJson(
            JSONObject("""{"type":"speak","seq":4,"speech_text":"Done","caption_text":"Done","chips":["OK"]}""")
        ) as StreamMessageDto.Speak
        assertEquals(listOf("OK"), speak.chips)

        val err = StreamMessageDto.fromJson(
            JSONObject("""{"type":"error","seq":5,"code":"SNAPSHOT_RESYNC_REQUIRED","message":"resync","retryable":true}""")
        ) as StreamMessageDto.Error
        assertTrue(err.retryable)
        assertEquals("SNAPSHOT_RESYNC_REQUIRED", err.code)
    }

    @Test
    fun stream_client_initializes_from_event_seq_and_syncs_on_server_ack() {
        val sentFrames = mutableListOf<JSONObject>()
        var capturedListener: okhttp3.WebSocketListener? = null
        val fakeWebSocket = object : okhttp3.WebSocket {
            override fun request(): okhttp3.Request = okhttp3.Request.Builder().url("http://localhost:8010").build()
            override fun queueSize(): Long = 0L
            override fun send(text: String): Boolean {
                sentFrames.add(JSONObject(text))
                return true
            }
            override fun send(bytes: okio.ByteString): Boolean = true
            override fun close(code: Int, reason: String?): Boolean = true
            override fun cancel() {}
        }
        val fakeOkHttp = object : okhttp3.OkHttpClient() {
            override fun newWebSocket(request: okhttp3.Request, listener: okhttp3.WebSocketListener): okhttp3.WebSocket {
                capturedListener = listener
                return fakeWebSocket
            }
        }

        val stream = SessionStreamClient(
            baseUrl = "http://localhost:8010",
            sessionId = "sess_seq",
            jwtProvider = { "jwt" },
            onMessage = {},
            client = fakeOkHttp,
            initialSeq = 3,
        )
        stream.connect()
        stream.sendScreenUpdate(sampleSnap("snap_a"))
        assertEquals(4, sentFrames.last().getInt("seq"))

        // Server hello ack reports higher seq -> counter jumps past it
        capturedListener!!.onMessage(
            fakeWebSocket,
            """{"type":"ack","seq":0,"ack_seq":7,"resumed":true,"session_id":"sess_seq"}""",
        )
        stream.sendScreenUpdate(sampleSnap("snap_b", sig = "sig_other"))
        assertEquals(8, sentFrames.last().getInt("seq"))
        stream.close()
    }
}
