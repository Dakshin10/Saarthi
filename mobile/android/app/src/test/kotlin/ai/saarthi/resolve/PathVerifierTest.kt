package ai.saarthi.resolve

import ai.saarthi.net.model.NodeMatcherDto
import ai.saarthi.net.model.ScreenSpecDto
import ai.saarthi.net.model.WindowKind
import ai.saarthi.replay.Fx
import ai.saarthi.resolve.ClickAttributor.Attribution
import ai.saarthi.resolve.GuidanceStepNavigator.StepSpec
import ai.saarthi.resolve.PathVerifier.Verdict
import org.junit.Assert.assertEquals
import org.junit.Test

class PathVerifierTest {

    private val pkg = "com.whatsapp"
    private fun step(id: String, label: String, title: String, kind: WindowKind = WindowKind.APPLICATION, post: PostSpec? = null) =
        StepSpec(stepId = id, caption = id, speechText = id, labels = listOf(label),
            pre = ScreenSpecDto(pkg, windowKind = kind, titleAny = listOf(title), mustHave = listOf(NodeMatcherDto(textAny = listOf(label)))),
            post = post)

    private val steps = listOf(
        step("a", "Settings", "WhatsApp"),
        step("b", "Chats", "Settings"),
        step("c", "Font size", "Chats", post = PostSpec.Legacy(PostconditionEvaluator.Postcondition.AnyOfLabels(listOf("Small")))),
    )

    private fun screen(title: String, label: String) = Fx.screen(pkg, Fx.title(title), Fx.row("r", label))
    private fun verify(i: Int, snap: ai.saarthi.screen.ScreenSnapshot, click: Attribution = Attribution.None, goal: PostSpec? = null) =
        PathVerifier.verify(PathVerifier.Input(steps, i, snap, click, goal, setOf(pkg))).verdict

    @Test fun `still here`() = assertEquals(Verdict.StillHere(Attribution.None), verify(1, screen("Settings", "Chats")))
    @Test fun `skip ahead`() = assertEquals(Verdict.SkipAhead(2), verify(0, screen("Chats", "Font size")))
    @Test fun `reanchor`() = assertEquals(Verdict.Reanchor(0), verify(2, screen("WhatsApp", "Settings")))
    @Test fun `off app`() = assertEquals(Verdict.OffApp("com.android.chrome"), verify(1, Fx.screen("com.android.chrome", Fx.row("x", "x"))))
    @Test fun `unknown`() = assertEquals(Verdict.UnknownScreen, verify(1, screen("Battery", "Usage")))
    @Test fun `ambiguous holds`() = assertEquals(Verdict.Hold, verify(1, Fx.screen(pkg, Fx.title("Settings"), Fx.row("r", "Other"))))

    @Test
    fun `advance needs a tap on the target and a true postcondition`() {
        val after = Fx.screen(pkg, Fx.title("Font size"), Fx.row("s", "Small"))
        assertEquals(Verdict.Completed, verify(2, after, Attribution.TapTarget))
        assertEquals("no tap: postcondition alone is not proof", Verdict.Hold, verify(2, after, Attribution.None))
    }

    @Test
    fun `goal post completes from any position`() {
        val goal = PostSpec.Legacy(PostconditionEvaluator.Postcondition.AnyOfLabels(listOf("Large"), pkg))
        assertEquals(Verdict.Completed, verify(0, Fx.screen(pkg, Fx.row("l", "Large")), goal = goal))
    }

    @Test
    fun `unexpected dialog vs dialog that is part of the path`() {
        val rate = Fx.screen(pkg, Fx.row("n", "Not now").copy(windowKind = WindowKind.DIALOG), top = WindowKind.DIALOG)
        assertEquals(Verdict.UnexpectedDialog, verify(1, rate))
        val legacy = steps.map { it.copy(pre = ScreenSpecDto(pkg)) }
        val popup = Fx.screen(pkg, Fx.row("s", "Chats").copy(windowKind = WindowKind.POPUP_MENU), top = WindowKind.POPUP_MENU)
        val v = PathVerifier.verify(PathVerifier.Input(legacy, 1, popup, allowedPackages = setOf(pkg))).verdict
        assertEquals("legacy step whose target is in the popup is on the path", Verdict.StillHere(Attribution.None), v)
    }
}
