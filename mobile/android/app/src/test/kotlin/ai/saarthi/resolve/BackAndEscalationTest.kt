package ai.saarthi.resolve

import ai.saarthi.net.model.WindowKind
import ai.saarthi.replay.Fx
import ai.saarthi.resolve.BackNavigation.BackTarget
import ai.saarthi.resolve.BackNavigation.NavMode
import ai.saarthi.resolve.EscalationLadder.Rung
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackAndEscalationTest {

    private val sysBack = Fx.node("nb", desc = "Back", rid = "com.android.systemui:id/back", clickable = true,
        b = listOf(0.1f, 0.95f, 0.3f, 1f), kind = WindowKind.SYSTEM)

    @Test
    fun `navigation_mode setting maps to modes and unknown is refined from the snapshot`() {
        assertEquals(NavMode.THREE_BUTTON, BackNavigation.navModeFromSetting(0))
        assertEquals(NavMode.TWO_BUTTON, BackNavigation.navModeFromSetting(1))
        assertEquals(NavMode.GESTURE, BackNavigation.navModeFromSetting(2))
        assertEquals(NavMode.UNKNOWN, BackNavigation.navModeFromSetting(null))
        assertEquals(NavMode.THREE_BUTTON, BackNavigation.refineWithSnapshot(NavMode.UNKNOWN, Fx.screen("a", sysBack)))
        assertEquals(NavMode.GESTURE, BackNavigation.refineWithSnapshot(NavMode.UNKNOWN, Fx.screen("a", Fx.row("x", "x"))))
    }

    @Test
    fun `back priority - in-app up, then system back, then gesture hint`() {
        val up = Fx.node("up", desc = "Navigate up", cls = "android.widget.ImageButton", clickable = true, b = listOf(0.01f, 0.04f, 0.1f, 0.1f))
        assertEquals(BackTarget.InAppUp("up"), BackNavigation.resolveBackTarget(Fx.screen("a", up, sysBack), NavMode.THREE_BUTTON))
        assertEquals(BackTarget.SystemBack("nb"), BackNavigation.resolveBackTarget(Fx.screen("a", sysBack), NavMode.THREE_BUTTON))
        assertEquals(BackTarget.GestureHint, BackNavigation.resolveBackTarget(Fx.screen("a", sysBack), NavMode.GESTURE))
        assertEquals(BackTarget.GestureHint, BackNavigation.resolveBackTarget(Fx.screen("a"), NavMode.TWO_BUTTON))
    }

    @Test
    fun `localized system back labels are recognised`() {
        val ta = Fx.node("nb", desc = "பின்செல்", clickable = true, b = listOf(0.1f, 0.95f, 0.3f, 1f), kind = WindowKind.SYSTEM)
        val hi = Fx.node("nb", desc = "वापस", clickable = true, b = listOf(0.1f, 0.95f, 0.3f, 1f), kind = WindowKind.SYSTEM)
        assertEquals("nb", BackNavigation.systemBackNode(Fx.screen("a", ta)))
        assertEquals("nb", BackNavigation.systemBackNode(Fx.screen("a", hi)))
    }

    @Test
    fun `system nav bar labels are never matched as step targets`() {
        val home = Fx.node("home", desc = "Home", clickable = true, b = listOf(0.4f, 0.95f, 0.6f, 1f), kind = WindowKind.SYSTEM)
        val res = StepResolver.resolveOnSnapshot(ai.saarthi.net.model.TargetSpecDto(labels = listOf("Home")), Fx.screen("a", home))
        assertTrue(!res.isFound)
    }

    @Test
    fun `ladder climbs only applicable rungs in order`() {
        val l = EscalationLadder()
        val all = EscalationLadder.Context(true, false, true, true, true, false)
        assertEquals(Rung.RESETTLE, l.next(all))
        assertEquals(Rung.SCROLL_HINT, l.next(all))
        assertEquals("scroll hint persists while the list can still scroll", Rung.SCROLL_HINT, l.next(all))
        assertEquals(Rung.OVERFLOW_MENU, l.next(all.copy(scrollExhausted = true)))
        assertEquals(Rung.REPLAN, l.next(all))
        assertEquals(Rung.VISION, l.next(all))
        assertEquals(Rung.HONEST_FAILURE, l.next(all))
        val sensitive = EscalationLadder().apply { next(all) }
        val ctx = all.copy(hasScrollableContainer = false, hasOverflowMenu = false, replanAvailable = false, sensitiveScreen = true)
        assertEquals("vision never on sensitive screens", Rung.HONEST_FAILURE, sensitive.next(ctx))
    }

    @Test
    fun `hysteresis - wrong verdicts need two settles or a wrong tap, correct ones apply at once`() {
        val g = HysteresisGate()
        assertTrue(!g.admit(PathVerifier.Verdict.UnknownScreen, false))
        assertTrue(g.admit(PathVerifier.Verdict.UnknownScreen, false))
        assertTrue(!g.admit(PathVerifier.Verdict.UnknownScreen, false))
        assertTrue("streak broken by a correct verdict", g.admit(PathVerifier.Verdict.SkipAhead(2), false))
        assertTrue(!g.admit(PathVerifier.Verdict.UnknownScreen, false))
        assertTrue("different kind restarts the streak", !g.admit(PathVerifier.Verdict.UnexpectedDialog, false))
        assertTrue(g.admit(PathVerifier.Verdict.UnexpectedDialog, true))
    }

    @Test
    fun `nav graph BFS finds forward route and back distance`() {
        val n = { sig: String, t: String -> ai.saarthi.net.model.NavGraphNodeDto(sig, ai.saarthi.net.model.ScreenSpecDto("p", titleAny = listOf(t))) }
        val e = { a: String, b: String -> ai.saarthi.net.model.NavGraphEdgeDto(a, b, ai.saarthi.net.model.TargetSpecDto(labels = listOf(b))) }
        val g = LocalNavGraph(ai.saarthi.net.model.NavGraphSubsetDto("p", nodes = listOf(n("A", "Home"), n("B", "Settings"), n("C", "Chats"), n("D", "Storage")),
            edges = listOf(e("A", "B"), e("B", "C"), e("B", "D"), e("D", "C"))))
        assertEquals(listOf("B", "C"), g.shortestPath("A", "C")!!.map { it.toSignature })
        assertEquals(1, g.backDistance("D", setOf("B")))
        assertEquals(null, g.shortestPath("C", "A"))
        assertEquals("C", g.locate(Fx.screen("p", Fx.title("Chats")))?.signature)
    }

    @Test
    fun `row 20 app compatibility - not installed, out of range, in range`() {
        assertEquals(AppCompatibility.Result.NotInstalled, AppCompatibility.check("com.whatsapp", false, null, null, null))
        assertEquals(AppCompatibility.Result.Ok, AppCompatibility.check("com.whatsapp", true, "2.24.10.3", "2.24.9", null))
        assertTrue(AppCompatibility.check("com.whatsapp", true, "2.23.1", "2.24.0", null) is AppCompatibility.Result.Unsupported)
        assertTrue(AppCompatibility.check("com.whatsapp", true, "3.0", null, "2.99") is AppCompatibility.Result.Unsupported)
        assertEquals("Settings is always present", AppCompatibility.Result.Ok, AppCompatibility.check("com.android.settings", false, null, "99", null))
        assertTrue(AppCompatibility.compareVersions("2.24.10", "2.24.9") > 0)
        assertEquals(0, AppCompatibility.compareVersions("2.24", "2.24.0"))
        assertTrue("beta suffix ignored", AppCompatibility.compareVersions("2.24.1-beta", "2.24.1") == 0)
        assertEquals("2.20" to "2.30", AppCompatibility.parseRange("""{"min":"2.20","max":"2.30"}"""))
        assertEquals(null to null, AppCompatibility.parseRange("*"))
        assertEquals("2.1" to null, AppCompatibility.parseRange("2.1"))
    }
}

