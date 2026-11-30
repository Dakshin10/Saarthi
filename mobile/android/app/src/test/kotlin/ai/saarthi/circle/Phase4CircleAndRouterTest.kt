package ai.saarthi.circle

import ai.saarthi.ai.ModelRouter
import ai.saarthi.ai.PerceptionStrategy
import ai.saarthi.screen.RedactedElement
import ai.saarthi.screen.RedactedSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase4CircleAndRouterTest {

    @Test
    fun polygonSelectionExcludesNeighbourRowsAndPrefersButtonOverContainer() {
        val row1 = RedactedElement("e0", "Font size", null, "id/font_size", "button", listOf(0.1f, 0.2f, 0.9f, 0.3f), "top_center", true, true)
        val row2 = RedactedElement("e1", "Wallpaper", null, "id/wallpaper", "button", listOf(0.1f, 0.4f, 0.9f, 0.5f), "middle_center", true, true)
        val container = RedactedElement("e2", "Settings list", null, "id/list", "scroll_view", listOf(0.0f, 0.1f, 1.0f, 0.9f), "middle_center", false, true)
        val snapshot = RedactedSnapshot("s1", "com.whatsapp", null, listOf(container, row1, row2), false, false, "en", "sig1")

        // Lasso drawn tightly around row1 (1000x2000 screen -> row1 is y 400..600)
        val lasso = listOf(
            SelectionPoint(120, 410),
            SelectionPoint(880, 410),
            SelectionPoint(880, 590),
            SelectionPoint(120, 590),
        )
        val selection = ScreenSelection.fromPath(SelectionShape.CIRCLE, lasso, "com.whatsapp", "sig1", 100L)
        val target = SelectionResolver.resolve(selection, snapshot, 1000, 2000)

        assertTrue(target.isResolved)
        assertEquals("e0", target.element?.id)
        assertTrue(SelectionResolver.Action.TAP in target.possibleActions)

        val decision = PerceptionStrategy.decide(target)
        assertEquals(PerceptionStrategy.Mode.ACCESSIBILITY_ONLY, decision.mode)
        assertFalse(decision.needsPixels)
    }

    @Test
    fun perceptionStrategyEscalatesToVisionOnlyWhenTreeEmptyAndModelRouterRespectsOffline() {
        val emptyTarget = SelectionResolver.SelectedTarget(
            element = null,
            confidence = 0,
            alternatives = emptyList(),
            selectedText = "",
            possibleActions = emptySet(),
            surroundingContext = "",
            ambiguous = false,
            reason = "no accessibility semantics",
        )
        val visionDecision = PerceptionStrategy.decide(emptyTarget)
        assertEquals(PerceptionStrategy.Mode.VISION_ONLY, visionDecision.mode)
        assertTrue(visionDecision.needsPixels)
        assertFalse(PerceptionStrategy.isSatisfiable(visionDecision, visionAvailable = false))
        assertTrue(PerceptionStrategy.isSatisfiable(visionDecision, visionAvailable = true))

        assertTrue(ModelRouter.route(ModelRouter.Task.TARGET_RESOLUTION) is ModelRouter.Route.OnDevice)
        assertTrue(ModelRouter.route(ModelRouter.Task.VOICE_INTERACTION) is ModelRouter.Route.WisprFlow)
        assertTrue(
            ModelRouter.route(
                ModelRouter.Task.AGENT_PLANNING,
                ModelRouter.Requirements(offline = true),
            ) is ModelRouter.Route.Unavailable
        )
    }
}
