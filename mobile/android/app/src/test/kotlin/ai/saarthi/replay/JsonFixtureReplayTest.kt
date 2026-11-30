package ai.saarthi.replay

import ai.saarthi.accessibility.SettleDetector
import ai.saarthi.resolve.ClickAttributor.Attribution
import ai.saarthi.resolve.PostSpec
import ai.saarthi.resolve.RecipeAdapter
import ai.saarthi.screen.ScreenSnapshot
import ai.saarthi.session.GuidanceSessionController.Effect
import ai.saarthi.session.GuidanceSessionController.Msg
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 11 fixture format: JSON with redacted ScreenSnapshots + a timestamped event timeline
 * (screen / content / content_burst / tap / end) and expectations. Recorded on device with the
 * debug SnapshotRecorder (snapshots) and replayed here through SettleDetector + GuidanceSessionController.
 */
class JsonFixtureReplayTest {

    private fun load(name: String): JSONObject {
        val stream = requireNotNull(javaClass.classLoader?.getResourceAsStream("replay/$name")) { "missing fixture $name" }
        return JSONObject(stream.bufferedReader(Charsets.UTF_8).readText())
    }

    private fun loadPlan(fx: JSONObject): Recipes.Loaded {
        val lang = fx.optString("lang", "en")
        if (fx.has("steps")) {
            val pkg = fx.optString("app_package", "")
            val steps = RecipeAdapter.parseNavigatorSteps(fx.getJSONArray("steps").toString(), lang, pkg)
            val goalPost = PostSpec.fromJson(fx.optJSONObject("goal_post"))
            return Recipes.Loaded(steps = steps, goalPost = goalPost, appPackage = pkg)
        }
        return Recipes.load(fx.getString("recipe"), lang)
    }

    /** Runs a fixture and checks its `expect` block. */
    private fun runFixture(fx: JSONObject): ReplayRunner {
        assertEquals("saarthi.replay.v1", fx.getString("format"))
        val loaded = loadPlan(fx)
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
                "content" -> runner.show(snaps[ev.getInt("snapshot")], SettleDetector.EventKind.CONTENT)
                "content_burst" -> {
                    val snap = snaps[ev.getInt("snapshot")]
                    val count = ev.getInt("count")
                    val stepMs = ev.getLong("step_ms")
                    repeat(count) {
                        runner.show(snap, SettleDetector.EventKind.CONTENT)
                        runner.advance(stepMs)
                    }
                    lastT += count * stepMs
                }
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
        if (expect.has("max_hides")) {
            assertTrue("hideCount=${runner.hideCount} > max_hides=${expect.getInt("max_hides")}", runner.hideCount <= expect.getInt("max_hides"))
        }
        if (expect.has("min_settled")) {
            assertTrue("verdicts=${runner.verdicts.size} < min_settled=${expect.getInt("min_settled")}", runner.verdicts.size >= expect.getInt("min_settled"))
        }
        if (expect.optBoolean("cleared_recovery", false)) {
            assertTrue("expected Effect.ClearRecovery", runner.effects.any { it is Effect.ClearRecovery })
        }
        if (expect.optBoolean("stays_paused", false)) {
            assertFalse("must not ResumeFromPause on blank package", runner.effects.any { it is Effect.ResumeFromPause })
        }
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
    fun `youtube loading_layout frame does not block initial settle`() {
        runFixture(load("youtube_loading_layout_settles.json"))
    }

    @Test
    fun `high_level_plan without postcondition advances on target tap plus new screen`() {
        runFixture(load("high_level_plan_no_post_advance.json"))
    }

    @Test
    fun `continuous content events on settled screen do not trigger hide flicker`() {
        runFixture(load("continuous_content_no_flicker.json"))
    }

    @Test
    fun `recovery arrow clears once target appears on settled screen`() {
        runFixture(load("recovery_arrow_clears_on_target_found.json"))
    }

    @Test
    fun `off-app pause does not resume prematurely on blank Saarthi snapshot`() {
        runFixture(load("off_app_blank_package_no_premature_resume.json"))
    }

    @Test
    fun `samsung one ui settings snapshot resolves Connections without false recovery`() {
        runFixture(load("samsung_settings_wifi_step.json"))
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
