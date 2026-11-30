package ai.saarthi.replay

import ai.saarthi.accessibility.SettleDetector
import ai.saarthi.resolve.ClickAttributor.Attribution
import ai.saarthi.screen.ScreenSnapshot
import ai.saarthi.session.GuidanceSessionController.Effect
import ai.saarthi.session.GuidanceSessionController.Msg
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 11 fixture format: JSON with redacted ScreenSnapshots + a timestamped event timeline
 * (screen / tap / end) and expectations. Recorded on device with the debug SnapshotRecorder
 * (snapshots) and replayed here through SettleDetector + GuidanceSessionController.
 */
class JsonFixtureReplayTest {

    private fun load(name: String): JSONObject {
        val stream = requireNotNull(javaClass.classLoader?.getResourceAsStream("replay/$name")) { "missing fixture $name" }
        return JSONObject(stream.bufferedReader(Charsets.UTF_8).readText())
    }

    /** Runs a fixture and checks its `expect` block. */
    private fun runFixture(fx: JSONObject): ReplayRunner {
        assertEquals("saarthi.replay.v1", fx.getString("format"))
        val loaded = Recipes.load(fx.getString("recipe"), fx.optString("lang", "en"))
        val runner = ReplayRunner(loaded, fx.optInt("start_index", 0))
        val snaps = fx.getJSONArray("snapshots").let { a -> (0 until a.length()).map { ScreenSnapshot.fromJson(a.getJSONObject(it)) } }
        val timeline = fx.getJSONArray("timeline")
        var lastT = 0L
        for (i in 0 until timeline.length()) {
            val ev = timeline.getJSONObject(i)
            val t = ev.getLong("t_ms")
            runner.advance((t - lastT).coerceAtLeast(0L))
            lastT = t
            when (ev.getString("event")) {
                "screen" -> runner.show(snaps[ev.getInt("snapshot")], SettleDetector.EventKind.WINDOW_STATE)
                "tap" -> runner.tap(
                    when (ev.getString("attribution")) {
                        "TAP_TARGET" -> Attribution.TapTarget
                        "TAP_OTHER" -> Attribution.TapOther(ev.optString("summary", "control"))
                        else -> Attribution.None
                    },
                )
                "end" -> runner.advance(SETTLE_TAIL_MS)
            }
        }
        val expect = fx.getJSONObject("expect")
        assertEquals("completed", expect.getBoolean("completed"), runner.effects.any { it is Effect.Complete })
        assertEquals("final index", expect.getInt("final_index"), runner.index)
        assertTrue("wrong verdicts", runner.wrongVerdictsShown <= expect.getInt("max_wrong_verdicts"))
        expect.optJSONArray("said")?.let { arr ->
            (0 until arr.length()).forEach { k -> assertTrue("said ${arr.getString(k)}", runner.said(Msg.valueOf(arr.getString(k)))) }
        }
        return runner
    }

    @Test
    fun `wifi toggle fixture - wrong switch then right switch completes on goal_post`() {
        runFixture(load("wifi_toggle_complete.json"))
    }

    @Test
    fun `fixture snapshots survive a json round trip unchanged`() {
        val fx = load("wifi_toggle_complete.json")
        val first = ScreenSnapshot.fromJson(fx.getJSONArray("snapshots").getJSONObject(0))
        assertEquals(first, ScreenSnapshot.fromJson(JSONObject(first.toJson().toString())))
    }

    private companion object {
        const val SETTLE_TAIL_MS = 1_000L
    }
}
