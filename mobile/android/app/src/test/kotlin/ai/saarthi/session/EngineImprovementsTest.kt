package ai.saarthi.session

import ai.saarthi.accessibility.SettleDetector
import ai.saarthi.net.model.TargetSpecDto
import ai.saarthi.resolve.GuidanceConfig
import ai.saarthi.resolve.GuidanceStepNavigator.StepSpec
import ai.saarthi.resolve.StepResolver
import ai.saarthi.screen.RedactedElement
import ai.saarthi.screen.RedactedSnapshot
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineImprovementsTest {

    @Test
    fun perOemLabels_resolve_oem_specific_target_when_oem_matches() {
        val raw = JSONObject(
            """
            {
              "labels": ["Connections"],
              "oem_labels": {
                "samsung": ["Connections"],
                "pixel": ["Network & internet"]
              }
            }
            """.trimIndent()
        )
        val spec = TargetSpecDto.fromJson(raw)
        assertEquals(listOf("Network & internet"), spec.oemLabels["pixel"])

        val snap = RedactedSnapshot(
            snapshotId = "s1",
            packageName = "com.android.settings",
            windowClass = null,
            elements = listOf(
                RedactedElement(
                    id = "e0",
                    text = "Connections",
                    contentDesc = null,
                    viewId = null,
                    role = "list_item",
                    boundsNorm = listOf(0.05f, 0.2f, 0.95f, 0.3f),
                    region = "center",
                    clickable = true,
                    visible = true,
                ),
                RedactedElement(
                    id = "e1",
                    text = "Network & internet",
                    contentDesc = null,
                    viewId = null,
                    role = "list_item",
                    boundsNorm = listOf(0.05f, 0.35f, 0.95f, 0.45f),
                    region = "center",
                    clickable = true,
                    visible = true,
                ),
            ),
            truncated = false,
            imeVisible = false,
            uiLocaleGuess = "en",
            signature = "sig1",
        )

        val pixelRes = StepResolver.resolve(spec, snap, oem = "pixel")
        assertEquals(StepResolver.Status.RESOLVED, pixelRes.status)
        assertEquals("e1", pixelRes.elementId)

        val samsungRes = StepResolver.resolve(spec, snap, oem = "samsung")
        assertEquals(StepResolver.Status.RESOLVED, samsungRes.status)
        assertEquals("e0", samsungRes.elementId)
    }

    @Test
    fun uiTimeoutFactor_scales_idle_delays_and_settle_cap() {
        assertEquals(1.0f, GuidanceSessionController.computeUiTimeoutFactor(0), 0.001f)
        assertEquals(1.0f, GuidanceSessionController.computeUiTimeoutFactor(10_000), 0.001f)
        assertEquals(2.0f, GuidanceSessionController.computeUiTimeoutFactor(20_000), 0.001f)
        assertEquals(2.5f, GuidanceSessionController.computeUiTimeoutFactor(60_000), 0.001f)

        val ctrl = GuidanceSessionController(
            initialSteps = listOf(StepSpec(caption = "Tap", speechText = "Tap", labels = listOf("Tap"))),
            uiTimeoutFactor = 2.0f,
        )
        ctrl.start(0, nowMs = 0L)
        // With factor 2.0, idle1 moves from 10s to 20s
        val before = ctrl.onIdleCheck(GuidanceConfig.IDLE_STAGE_1_MS + 500L)
        assertTrue(before.first.isEmpty())
        val after = ctrl.onIdleCheck(GuidanceConfig.IDLE_STAGE_1_MS * 2L + 10L)
        assertTrue(after.first.any { it is GuidanceSessionController.Effect.Say && it.msg == GuidanceSessionController.Msg.IDLE_REPEAT })

        // SettleDetector cap scales from 1500ms to 3000ms
        val settle = SettleDetector(quietMs = 350L, capMs = 1500L).apply { setUiTimeoutFactor(2.0f) }
        settle.onEvent(SettleDetector.EventKind.CONTENT, 0L)
        settle.onEvent(SettleDetector.EventKind.CONTENT, 1300L)
        // Next deadline is min(1650, 3000) = 1650 (not capped at 1500)
        assertEquals(1650L, settle.nextDeadline())
    }

    @Test
    fun sessionResumeState_roundtrips_json_checks_freshness_and_restores_controller() {
        val state = SessionResumeStore.ResumeState(
            planId = "plan_wifi",
            targetPackage = "com.android.settings",
            stepsJson = """[{"step_id":"w1","caption_text":"Tap Settings"}]""",
            goalPostJson = """{"type":"screen"}""",
            completionText = "All done",
            language = "ta",
            stepIndex = 2,
            recoveries = 3,
            savedAtMs = 1_000_000L,
        )
        val parsed = SessionResumeStore.ResumeState.fromJsonString(state.toJsonString())
        assertNotNull(parsed)
        assertEquals("plan_wifi", parsed!!.planId)
        assertEquals(2, parsed.stepIndex)
        assertEquals(3, parsed.recoveries)
        assertEquals("ta", parsed.language)
        assertTrue(parsed.isFresh(nowMs = 1_000_000L + 60_000L))
        assertFalse(parsed.isFresh(nowMs = 1_000_000L + SessionResumeStore.DEFAULT_MAX_AGE_MS + 1L))
        assertNull(SessionResumeStore.ResumeState.fromJsonString("{}"))

        val steps = listOf(
            StepSpec(stepId = "s1", caption = "One", speechText = "One", labels = listOf("One")),
            StepSpec(stepId = "s2", caption = "Two", speechText = "Two", labels = listOf("Two")),
            StepSpec(stepId = "s3", caption = "Three", speechText = "Three", labels = listOf("Three")),
        )
        val ctrl = GuidanceSessionController(steps)
        ctrl.start(0, 0L)
        ctrl.restoreProgress(savedStepIndex = 2, savedRecoveries = 3)
        assertEquals(2, ctrl.index)
        assertEquals(3, ctrl.recoveries)
        assertTrue(ctrl.slowMode)
    }
}
