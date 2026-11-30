package ai.saarthi.session

import ai.saarthi.resolve.EscalationLadder
import ai.saarthi.resolve.PathVerifier.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GuidanceMetricsTest {

    @Test
    fun `tracks step success rate, recovery time, recoveries, and max ladder rung`() {
        val m = GuidanceMetrics()
        m.onStepEntered()
        m.onVerdict(Verdict.Advance(1), nowMs = 1000L)
        m.onVerdict(Verdict.RecoverBack("wrong_subscreen"), nowMs = 2000L)
        m.onRecoveryCounted(2000L)
        m.onRecoveryClickDispatched()
        m.onVerdict(Verdict.Reanchor(1), nowMs = 3500L, hadRecoveryAction = true)
        m.onVerdict(Verdict.Completed, nowMs = 4500L)
        m.onLadderRung(EscalationLadder.Rung.SCROLL_HINT)
        m.onLadderRung(EscalationLadder.Rung.OVERFLOW_MENU)

        assertEquals(2, m.stepsAttempted)
        assertEquals(2, m.stepsSucceeded)
        assertEquals(1.0f, m.stepSuccessRate, 0.001f)
        assertEquals(0, m.falseAlarmProxyCount)
        assertEquals(1, m.recoveriesPerSession)
        assertEquals(1500L, m.avgRecoveryTimeMs)
        assertEquals(3, m.maxLadderLevel)
    }

    @Test
    fun `wrong verdict followed immediately by MATCH without recovery click increments false alarm proxy`() {
        val m = GuidanceMetrics()
        m.onStepEntered()
        m.onVerdict(Verdict.UnknownScreen, nowMs = 1000L)
        m.onRecoveryCounted(1000L)
        // Next frame returns directly to a MATCH without any recovery click
        m.onVerdict(Verdict.StillHere(ai.saarthi.resolve.ClickAttributor.Attribution.None), nowMs = 1400L)

        assertEquals(1, m.falseAlarmProxyCount)
        assertEquals(400L, m.lastRecoveryTimeMs)
        assertTrue(m.formatSummary().contains("fa=1"))
    }
}
