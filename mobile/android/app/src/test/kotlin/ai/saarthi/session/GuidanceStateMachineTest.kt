package ai.saarthi.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuidanceStateMachineTest {

    @Test
    fun `transitions are logged with redacted reasons and capped scores`() {
        var t = 0L
        val sm = GuidanceStateMachine(clock = { t++ })
        assertTrue(sm.transition(GuidanceState.Launching, "start", 0))
        assertTrue(sm.transition(GuidanceState.Locating, "start", 0))
        assertTrue(sm.transition(GuidanceState.Guiding, "target found: \"Ravi's chat\"", 1, listOf(1 to 0.9f, 2 to 0.4f, 0 to 0.1f, 3 to 0f), "TapTarget"))
        val last = sm.transitions.last()
        assertEquals("LOCATING", last.from)
        assertEquals("GUIDING", last.to)
        assertFalse("no screen text in the log", last.reason.contains(' ') || last.reason.contains('"'))
        assertEquals(3, last.topScores.size)
        assertEquals("TapTarget", last.click)
    }

    @Test
    fun `idle can only start a session, terminal states only restart`() {
        val sm = GuidanceStateMachine()
        assertFalse(sm.transition(GuidanceState.Guiding, "x", 0))
        sm.transition(GuidanceState.Launching, "s", 0)
        sm.transition(GuidanceState.Completed, "goal_post", 3)
        assertFalse(sm.transition(GuidanceState.Guiding, "late_event", 3))
        assertTrue(sm.transition(GuidanceState.Launching, "new_session", 0))
    }

    @Test
    fun `engine states map onto the existing coarse Pigeon states`() {
        assertEquals(SessionCoordinator.State.GUIDING, GuidanceState.ScrollHint.toCoordinatorState())
        assertEquals(SessionCoordinator.State.VERIFYING, GuidanceState.WaitingLoading.toCoordinatorState())
        assertEquals(SessionCoordinator.State.RECOVERING, GuidanceState.RecoverBack.toCoordinatorState())
        assertEquals(SessionCoordinator.State.PAUSED, GuidanceState.PausedOffApp.toCoordinatorState())
        assertEquals(SessionCoordinator.State.DONE, GuidanceState.Completed.toCoordinatorState())
    }

    @Test
    fun `log is bounded`() {
        val sm = GuidanceStateMachine(maxLog = 5)
        sm.transition(GuidanceState.Launching, "s", 0)
        repeat(20) { i -> sm.transition(if (i % 2 == 0) GuidanceState.Guiding else GuidanceState.Settling, "r", i) }
        assertEquals(5, sm.transitions.size)
    }
}
