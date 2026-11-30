package ai.saarthi.replay

import ai.saarthi.accessibility.SettleDetector
import ai.saarthi.net.model.NavGraphEdgeDto
import ai.saarthi.net.model.NavGraphNodeDto
import ai.saarthi.net.model.NavGraphSubsetDto
import ai.saarthi.net.model.NodeMatcherDto
import ai.saarthi.net.model.ScreenSpecDto
import ai.saarthi.net.model.ScrollHint
import ai.saarthi.net.model.StepAction
import ai.saarthi.net.model.TargetContextDto
import ai.saarthi.net.model.TargetSpecDto
import ai.saarthi.net.model.WindowKind
import ai.saarthi.resolve.BackNavigation
import ai.saarthi.resolve.EscalationLadder
import ai.saarthi.resolve.GuidanceConfig
import ai.saarthi.resolve.GuidanceStepNavigator.StepSpec
import ai.saarthi.resolve.LocalNavGraph
import ai.saarthi.resolve.PathVerifier.Verdict
import ai.saarthi.resolve.PostContext
import ai.saarthi.resolve.PostSpec
import ai.saarthi.resolve.ScrollHintState
import ai.saarthi.resolve.StepResolver
import ai.saarthi.resolve.TextEntryTracker
import ai.saarthi.safety.SensitiveScreenDetector
import ai.saarthi.screen.ScreenNormalizer
import ai.saarthi.screen.ScreenSnapshot
import ai.saarthi.session.GuidanceSessionController.Effect
import ai.saarthi.session.GuidanceSessionController.Msg
import ai.saarthi.session.GuidanceState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guidance Engine v2, Phase 6/11: one or more replay scenarios per edge-case row, run through
 * SettleDetector + GuidanceSessionController exactly as the service drives them.
 */
class EdgeCaseReplayTest {

    private val wa get() = Recipes.load(Recipes.WHATSAPP_FONT)
    private fun runner(recipe: String, start: Int = 0, lang: String = "en", nav: LocalNavGraph? = null,
                       mode: BackNavigation.NavMode = BackNavigation.NavMode.GESTURE) =
        ReplayRunner(Recipes.load(recipe, lang), start, nav, mode)

    private fun finalScreen(recipe: String, loaded: Recipes.Loaded, lang: String): ScreenSnapshot = when (recipe) {
        Recipes.WHATSAPP_FONT -> Screens.forStep(loaded, 4, lang, extra = listOf(
            Fx.node("fs_sub", text = Screens.pick(listOf("Large", "பெரியது", "बड़ा"), lang), b = listOf(0.05f, 0.6f, 0.9f, 0.64f)),
        ))
        Recipes.DISPLAY_FONT -> Fx.screen("com.android.settings", Fx.title("Font size"),
            Fx.row("rs", Screens.pick(listOf("Reset settings", "அமைப்புகளை மீட்டமை", "सेटिंग रीसेट करें"), lang)!!))
        else -> Screens.forStep(loaded, loaded.steps.lastIndex, lang, toggleChecked = true)
    }

    // Row 1 + happy path in each language, all three recipes; completion only on goal_post.
    @Test
    fun `row 1 happy path completes every recipe in en ta hi`() {
        for (recipe in Recipes.ALL) for (lang in listOf("en", "ta", "hi")) {
            val r = runner(recipe, lang = lang)
            r.settleOn(Screens.forStep(r.loaded, 0, lang))
            for (j in 0 until r.loaded.steps.lastIndex) {
                r.tapTarget().settleOn(Screens.forStep(r.loaded, j + 1, lang))
                assertEquals("$recipe/$lang after step $j", j + 1, r.index)
            }
            assertFalse("$recipe/$lang not complete before final action", r.effects.any { it is Effect.Complete })
            r.tapTarget().settleOn(finalScreen(recipe, r.loaded, lang))
            assertTrue("$recipe/$lang completes", r.effects.any { it is Effect.Complete })
            assertEquals(GuidanceState.Completed, r.controller.stateMachine.state)
            assertEquals("$recipe/$lang no false alarms", 0, r.wrongVerdictsShown)
        }
    }

    @Test
    fun `completion is never declared on the last tap alone, only on goal_post`() {
        val r = runner(Recipes.WIFI, start = 3)
        r.settleOn(Screens.forStep(r.loaded, 3))
        r.tapTarget().settleOn(Screens.forStep(r.loaded, 3, toggleChecked = false))
        assertFalse(r.effects.any { it is Effect.Complete })
        r.settleOn(Screens.forStep(r.loaded, 3, toggleChecked = true))
        assertTrue(r.effects.any { it is Effect.Complete })
    }

    // Row 2: tapped target, nothing yet / slow app.
    @Test
    fun `row 2 tapped target but app is slow waits and says loading`() {
        val r = runner(Recipes.WHATSAPP_FONT, start = 3)
        r.settleOn(Screens.forStep(r.loaded, 3))
        val spinner = Screens.forStep(r.loaded, 3, extra = listOf(Fx.node("pb", cls = "android.widget.ProgressBar", loading = true)))
        r.tapTarget().show(spinner).advance(3500)
        assertTrue(r.said(Msg.LOADING_WAIT))
        assertEquals(3, r.index)
        assertEquals(0, r.wrongVerdictsShown)
        r.settleOn(Screens.forStep(r.loaded, 4))
        assertEquals(4, r.index)
    }

    // Row 3: right control, different screen (A/B test).
    @Test
    fun `row 3 divergent screen with next target present advances and records divergence`() {
        // The recipe expects a "Chats" screen after tapping Chats; an A/B variant shows "Chat options".
        val steps = listOf(
            StepSpec(stepId = "a", caption = "Tap Chats", speechText = "Tap Chats", labels = listOf("Chats"),
                pre = ScreenSpecDto("com.whatsapp", titleAny = listOf("Settings"), mustHave = listOf(NodeMatcherDto(textAny = listOf("Chats")))),
                post = PostSpec.Screen(ScreenSpecDto("com.whatsapp", titleAny = listOf("Chats"), mustHave = listOf(NodeMatcherDto(textAny = listOf("Theme")))))),
            StepSpec(stepId = "b", caption = "Tap Font size", speechText = "Tap Font size", labels = listOf("Font size"),
                pre = ScreenSpecDto("com.whatsapp", titleAny = listOf("Chats"), mustHave = listOf(NodeMatcherDto(textAny = listOf("Theme"))))),
            StepSpec(stepId = "c", caption = "Tap Large", speechText = "Tap Large", labels = listOf("Large")),
        )
        val r = ReplayRunner(Recipes.Loaded(steps, null, "com.whatsapp"))
        r.settleOn(Fx.screen("com.whatsapp", Fx.title("Settings"), Fx.row("c", "Chats")))
        val abScreen = Fx.screen("com.whatsapp", Fx.title("Chat options"), Fx.row("fs", "Font size"))
        r.tapTarget().settleOn(abScreen)
        assertEquals(1, r.index)
        assertTrue(r.effects.any { it is Effect.RecordDivergence })
    }

    @Test
    fun `row 3 divergent screen without next target asks for a re-plan`() {
        val r = runner(Recipes.WHATSAPP_FONT, start = 3)
        r.settleOn(Screens.forStep(r.loaded, 3))
        r.tapTarget().settleOn(Fx.screen("com.whatsapp", Fx.title("New feature"), Fx.row("x", "Try it")))
        assertTrue(r.effects.any { it is Effect.RequestReplan })
    }

    // Row 4 + 22: non-interactive tap / idle.
    @Test
    fun `row 4 and 22 idle user gets a re-pulse, then an offer to explain again`() {
        val r = runner(Recipes.DISPLAY_FONT, start = 1)
        r.settleOn(Screens.forStep(r.loaded, 1))
        r.clearEffects()
        r.idle(10_500)
        assertTrue(r.effects.any { it is Effect.RePulse })
        assertTrue(r.said(Msg.IDLE_REPEAT))
        r.idle(15_000)
        assertTrue(r.said(Msg.EXPLAIN_AGAIN))
    }

    // Row 5: wrong button, same screen.
    @Test
    fun `row 5 wrong button on same screen says different button and does not move`() {
        for (recipe in Recipes.ALL) {
            val r = runner(recipe, start = 1)
            r.settleOn(Screens.forStep(r.loaded, 1))
            r.tapOther().settleOn(Screens.forStep(r.loaded, 1))
            assertTrue(recipe, r.said(Msg.DIFFERENT_BUTTON))
            assertEquals(recipe, 1, r.index)
            assertEquals(recipe, 0, r.wrongVerdictsShown)
        }
    }

    // Row 6 + 13: wrong tap opened a popup / unexpected dialog.
    @Test
    fun `row 6 wrong tap opens popup with cancel - highlight the close control`() {
        val r = runner(Recipes.WHATSAPP_FONT, start = 1)
        r.settleOn(Screens.forStep(r.loaded, 1))
        val popup = Fx.screen("com.whatsapp",
            Fx.row("m", "Mute notifications").copy(windowKind = WindowKind.POPUP_MENU),
            Fx.row("c", "Cancel", y = 0.4f).copy(windowKind = WindowKind.POPUP_MENU),
            top = WindowKind.POPUP_MENU)
        r.tapOther("Chat row").settleOn(popup)
        val back = r.effects.filterIsInstance<Effect.ShowBack>().single()
        assertTrue(back.target is BackNavigation.BackTarget.CloseControl)
    }

    @Test
    fun `row 6 popup without close control - tap outside`() {
        val r = runner(Recipes.WHATSAPP_FONT, start = 1)
        r.settleOn(Screens.forStep(r.loaded, 1))
        val sheet = Fx.screen("com.whatsapp", Fx.row("a", "Archive chat").copy(windowKind = WindowKind.BOTTOM_SHEET), top = WindowKind.BOTTOM_SHEET)
        r.tapOther().settleOn(sheet)
        val back = r.effects.filterIsInstance<Effect.ShowBack>().single()
        assertTrue(back.target is BackNavigation.BackTarget.TapOutside)
        assertEquals(Msg.TAP_OUTSIDE, back.msg)
    }

    @Test
    fun `row 13 unexpected rate-us dialog without a wrong tap needs two settles then shows Not now`() {
        val r = runner(Recipes.DISPLAY_FONT, start = 1)
        r.settleOn(Screens.forStep(r.loaded, 1))
        val rateUs = Fx.screen("com.android.settings",
            Fx.node("q", text = "Enjoying the app?", kind = WindowKind.DIALOG),
            Fx.row("n", "Not now").copy(windowKind = WindowKind.DIALOG),
            top = WindowKind.DIALOG)
        r.settleOn(rateUs)
        assertEquals("first settle is absorbed by hysteresis", 0, r.wrongVerdictsShown)
        r.show(rateUs, SettleDetector.EventKind.CONTENT).advance(600)
        val back = r.effects.filterIsInstance<Effect.ShowBack>().single()
        assertEquals("Not now", (back.target as BackNavigation.BackTarget.CloseControl).label)
    }

    // Row 7: known sub-screen, reroute forward vs back.
    private fun waGraph(withForwardEdge: Boolean): LocalNavGraph {
        val settings = NavGraphNodeDto("A", ScreenSpecDto("com.whatsapp", titleAny = listOf("Settings"), mustHave = listOf(NodeMatcherDto(textAny = listOf("Chats")))))
        val chats = NavGraphNodeDto("B", ScreenSpecDto("com.whatsapp", titleAny = listOf("Chats"), mustHave = listOf(NodeMatcherDto(textAny = listOf("Font size")))))
        val storage = NavGraphNodeDto("C", ScreenSpecDto("com.whatsapp", titleAny = listOf("Storage and data"), mustHave = listOf(NodeMatcherDto(textAny = listOf("Network usage")))))
        val edges = buildList {
            add(NavGraphEdgeDto("A", "B", TargetSpecDto(labels = listOf("Chats"))))
            add(NavGraphEdgeDto("A", "C", TargetSpecDto(labels = listOf("Storage and data"))))
            if (withForwardEdge) add(NavGraphEdgeDto("C", "B", TargetSpecDto(labels = listOf("Chat settings")), instructions = mapOf("en" to "Tap Chat settings")))
        }
        return LocalNavGraph(NavGraphSubsetDto("com.whatsapp", nodes = listOf(settings, chats, storage), edges = edges))
    }

    private val storageScreen get() = Fx.screen("com.whatsapp", Fx.title("Storage and data"), Fx.row("nu", "Network usage"), Fx.row("cs", "Chat settings", y = 0.5f))

    @Test
    fun `row 7 known sub-screen with a forward route reroutes instead of going back`() {
        val r = runner(Recipes.WHATSAPP_FONT, start = 4, nav = waGraph(withForwardEdge = true))
        r.settleOn(Screens.forStep(r.loaded, 4))
        r.tapOther("Storage and data").settleOn(storageScreen)
        assertTrue(r.lastVerdict is Verdict.Reroute)
        assertTrue(r.said(Msg.REROUTE))
        assertEquals("reroute_4_0", r.controller.currentStep?.stepId)
        r.tapTarget().settleOn(Screens.forStep(r.loaded, 4))
        assertEquals("back on the original path", "s5", r.controller.currentStep?.stepId)
    }

    @Test
    fun `row 7 known sub-screen without a shorter forward route recovers back`() {
        val r = runner(Recipes.WHATSAPP_FONT, start = 4, nav = waGraph(withForwardEdge = false))
        r.settleOn(Screens.forStep(r.loaded, 4))
        r.tapOther("Storage and data").settleOn(storageScreen)
        assertEquals(Verdict.RecoverBack("known_subscreen"), r.lastVerdict)
    }

    // Row 8 + 24/25: unknown screen, gesture vs three-button Back.
    @Test
    fun `row 8 unknown screen in gesture mode shows the swipe hint after two settles`() {
        val r = runner(Recipes.DISPLAY_FONT, start = 1)
        r.settleOn(Screens.forStep(r.loaded, 1))
        r.tapTarget().settleOn(Screens.forStep(r.loaded, 2))
        val unknown = Fx.screen("com.android.settings", Fx.title("Battery"), Fx.row("u", "Battery usage"))
        r.settleOn(unknown)
        assertEquals(0, r.wrongVerdictsShown)
        r.show(unknown, SettleDetector.EventKind.CONTENT).advance(600)
        val back = r.effects.filterIsInstance<Effect.ShowBack>().single()
        assertEquals(BackNavigation.BackTarget.GestureHint, back.target)
        assertEquals(Msg.GESTURE_BACK, back.msg)
    }

    @Test
    fun `row 8 unknown screen in three-button mode highlights the system Back node`() {
        val r = runner(Recipes.DISPLAY_FONT, start = 2, mode = BackNavigation.NavMode.THREE_BUTTON)
        r.settleOn(Screens.forStep(r.loaded, 2))
        val unknown = Fx.screen("com.android.settings", Fx.title("Battery"), Fx.row("u", "Battery usage"),
            Fx.node("nav_back", desc = "Back", rid = "com.android.systemui:id/back", clickable = true,
                b = listOf(0.1f, 0.95f, 0.3f, 1f), kind = WindowKind.SYSTEM))
        r.tapOther("Battery").settleOn(unknown)
        val back = r.effects.filterIsInstance<Effect.ShowBack>().single()
        assertEquals(BackNavigation.BackTarget.SystemBack("nav_back"), back.target)
    }

    @Test
    fun `row 8 in-app Up arrow is preferred over system back`() {
        val r = runner(Recipes.DISPLAY_FONT, start = 2, mode = BackNavigation.NavMode.THREE_BUTTON)
        r.settleOn(Screens.forStep(r.loaded, 2))
        val unknown = Fx.screen("com.android.settings", Fx.title("Battery"),
            Fx.node("up", desc = "Navigate up", cls = "android.widget.ImageButton", clickable = true, b = listOf(0.01f, 0.04f, 0.1f, 0.1f)),
            Fx.node("nav_back", desc = "Back", clickable = true, b = listOf(0.1f, 0.95f, 0.3f, 1f), kind = WindowKind.SYSTEM))
        r.tapOther().settleOn(unknown)
        assertEquals(BackNavigation.BackTarget.InAppUp("up"), r.effects.filterIsInstance<Effect.ShowBack>().single().target)
    }

    // Row 9 / 10: back too far, skip ahead.
    @Test
    fun `row 9 back too far re-anchors silently and row 10 fast user skips ahead`() {
        for (recipe in Recipes.ALL) {
            val r = runner(recipe, start = 2)
            r.settleOn(Screens.forStep(r.loaded, 2))
            r.settleOn(Screens.forStep(r.loaded, 1))
            assertEquals(recipe, Verdict.Reanchor(1), r.lastVerdict)
            assertFalse(recipe, r.effects.any { it is Effect.Say })
            val ahead = minOf(r.loaded.steps.lastIndex, 1 + ai.saarthi.resolve.GuidanceConfig.MAX_SKIP_AHEAD)
            r.settleOn(Screens.forStep(r.loaded, ahead))
            assertEquals(recipe, Verdict.SkipAhead(ahead), r.lastVerdict)
            assertEquals(recipe, 0, r.wrongVerdictsShown)
        }
    }

    // Missing click events: screen evidence alone advances.
    @Test
    fun `apps without click events advance from screen evidence only`() {
        for (recipe in Recipes.ALL) {
            val r = runner(recipe, start = 1)
            r.settleOn(Screens.forStep(r.loaded, 1))
            r.settleOn(Screens.forStep(r.loaded, 2))
            assertEquals(recipe, 2, r.index)
        }
    }

    // Row 11: left the app.
    @Test
    fun `row 11 leaving the app pauses after the grace period and resumes on return`() {
        val r = runner(Recipes.WHATSAPP_FONT, start = 2)
        r.settleOn(Screens.forStep(r.loaded, 2))
        r.settleOn(Fx.screen("com.android.chrome", Fx.row("u", "Search or type URL")))
        assertFalse("grace period", r.effects.any { it is Effect.PauseOffApp })
        r.advance(4_500)
        assertTrue(r.effects.any { it is Effect.PauseOffApp })
        assertEquals(GuidanceState.PausedOffApp, r.controller.stateMachine.state)
        r.settleOn(Screens.forStep(r.loaded, 2))
        assertTrue(r.effects.any { it is Effect.ResumeFromPause })
    }

    @Test
    fun `row 11 a brief visit to a notification shade does not pause`() {
        val r = runner(Recipes.WHATSAPP_FONT, start = 2)
        r.settleOn(Screens.forStep(r.loaded, 2))
        r.settleOn(Fx.screen("com.android.chrome", Fx.row("u", "x")), ms = 1_000)
        r.settleOn(Screens.forStep(r.loaded, 2))
        r.advance(5_000)
        assertFalse(r.effects.any { it is Effect.PauseOffApp })
    }

    // Row 12: expected dialog.
    @Test
    fun `row 12 expected permission dialog is guided as part of the step`() {
        val permission = ScreenSpecDto("com.whatsapp", windowKind = WindowKind.DIALOG, mustHave = listOf(NodeMatcherDto(textAny = listOf("Allow"))))
        val steps = listOf(
            StepSpec(stepId = "a", caption = "Tap Camera", speechText = "Tap Camera", labels = listOf("Camera"),
                pre = ScreenSpecDto("com.whatsapp", mustHave = listOf(NodeMatcherDto(textAny = listOf("Camera")))),
                expectedDialogs = listOf(permission)),
            StepSpec(stepId = "b", caption = "Tap shutter", speechText = "Tap shutter", labels = listOf("Shutter"),
                pre = ScreenSpecDto("com.whatsapp", mustHave = listOf(NodeMatcherDto(textAny = listOf("Shutter"))))),
        )
        val r = ReplayRunner(Recipes.Loaded(steps, null, "com.whatsapp"))
        r.settleOn(Fx.screen("com.whatsapp", Fx.row("c", "Camera")))
        val dialog = Fx.screen("com.whatsapp", Fx.row("al", "Allow").copy(windowKind = WindowKind.DIALOG),
            Fx.row("dn", "Don't allow", y = 0.4f).copy(windowKind = WindowKind.DIALOG), top = WindowKind.DIALOG)
        r.settleOn(dialog)
        assertEquals(Verdict.ExpectedDialog(0), r.lastVerdict)
        assertEquals(0, r.wrongVerdictsShown)
    }

    // Row 14: keyboard.
    @Test
    fun `row 14 unexpected keyboard is mentioned once`() {
        val r = runner(Recipes.DISPLAY_FONT, start = 1)
        val withIme = Screens.forStep(r.loaded, 1).let { it.copy(imeVisible = true) }
        r.settleOn(withIme)
        r.show(withIme, SettleDetector.EventKind.CONTENT).advance(600)
        assertEquals(1, r.effects.count { it is Effect.Say && it.msg == Msg.KEYBOARD_HINT })
    }

    // Rows 15, 16, 19: below the fold, overshoot, not found ladder.
    @Test
    fun `row 15 and 19 target missing climbs the ladder to a scroll hint, then honest failure`() {
        val r = runner(Recipes.DISPLAY_FONT, start = 2)
        val ctx = EscalationLadder.Context(hasScrollableContainer = true, scrollExhausted = false, hasOverflowMenu = false,
            replanAvailable = false, visionEnabled = false, sensitiveScreen = false)
        assertTrue(r.controller.onTargetMissing(ctx).contains(Effect.RequestResettle))
        val scroll = r.controller.onTargetMissing(ctx)
        assertTrue(scroll.contains(Effect.ScrollHint(down = true)))
        val done = ctx.copy(scrollExhausted = true)
        val last = r.controller.onTargetMissing(done)
        assertTrue(last.any { it is Effect.Say && it.msg == Msg.CANT_FIND })
        assertTrue(last.contains(Effect.Restart))
    }

    @Test
    fun `row 16 overshoot reverses the scroll hint`() {
        val s = ScrollHintState().apply { start(ScrollHint.DOWN) }
        s.onTargetVisible()
        assertTrue(s.onTargetLost())
        assertEquals(ScrollHintState.Dir.UP, s.direction)
        val end = ScrollHintState().apply { start(ScrollHint.DOWN) }
        assertTrue("end of list flips direction", end.onContainer(canScrollForward = false, canScrollBackward = true))
        assertEquals(ScrollHintState.Dir.UP, end.direction)
    }

    // Row 17: disabled target.
    @Test
    fun `row 17 disabled target explains the prerequisite once`() {
        val step = StepSpec(stepId = "save", caption = "Tap Save", speechText = "Tap Save", labels = listOf("Save"),
            disabledHint = mapOf("en" to "First type a name."))
        val r = ReplayRunner(Recipes.Loaded(listOf(step), null, "com.whatsapp"))
        val snap = Fx.screen("com.whatsapp", Fx.node("sv", text = "Save", cls = "android.widget.Button", clickable = true, enabled = false))
        val res = StepResolver.resolveOnSnapshot(TargetSpecDto(labels = listOf("Save")), snap)
        assertTrue(res.disabled)
        val first = r.controller.onTargetResolved(res, null)
        val again = r.controller.onTargetResolved(res, null)
        assertEquals(Effect.Say(Msg.DISABLED_TARGET, "First type a name."), first.single())
        assertTrue(again.isEmpty())
    }

    // Row 18: duplicate labels.
    @Test
    fun `row 18 duplicate labels are tie-broken by context, else low confidence with a position cue`() {
        val snap = Fx.screen("com.whatsapp",
            Fx.node("list1", cls = "android.widget.ListView", b = listOf(0f, 0.1f, 1f, 0.5f)),
            Fx.node("s1", text = "Settings", clickable = true, parentId = "list1", b = listOf(0.1f, 0.2f, 0.9f, 0.26f)),
            Fx.node("frame", cls = "android.widget.FrameLayout", b = listOf(0f, 0.5f, 1f, 1f)),
            Fx.node("s2", text = "Settings", clickable = true, parentId = "frame", b = listOf(0.1f, 0.7f, 0.9f, 0.76f)))
        val withContext = StepResolver.resolveOnSnapshot(TargetSpecDto(labels = listOf("Settings"), context = TargetContextDto(ancestorClass = "ListView")), snap)
        assertEquals("s1", withContext.elementId)
        assertEquals(StepResolver.Confidence.HIGH, withContext.confidence)
        val noContext = StepResolver.resolveOnSnapshot(TargetSpecDto(labels = listOf("Settings")), snap)
        assertEquals(StepResolver.Confidence.LOW, noContext.confidence)
        val r = ReplayRunner(Recipes.Loaded(listOf(StepSpec(caption = "c", speechText = "s", labels = listOf("Settings"))), null, "com.whatsapp"))
        val cues = r.controller.onTargetResolved(noContext, "at the top center of the screen")
        assertEquals(Effect.Say(Msg.POSITION_CUE, "at the top center of the screen"), cues.single())
    }

    // Row 20: app not installed / launch fallback is handled before guidance by AppLaunchHelper.
    @Test
    fun `row 20 a target app that never appears is reported as off-app, never guided blindly`() {
        val r = runner(Recipes.WHATSAPP_FONT, start = 1)
        r.settleOn(Fx.screen("com.android.vending", Fx.row("i", "Install")))
        r.advance(4_500)
        assertTrue(r.effects.any { it is Effect.PauseOffApp })
    }

    // Row 21: interstitial before step 1.
    @Test
    fun `row 21 login or whats-new screen before the first step asks the user to finish it`() {
        val r = runner(Recipes.WHATSAPP_FONT, start = 1)
        val whatsNew = Fx.screen("com.whatsapp", Fx.title("What's new"), Fx.row("c", "Continue"))
        r.settleOn(whatsNew)
        r.show(whatsNew, SettleDetector.EventKind.CONTENT).advance(600)
        assertTrue(r.said(Msg.INTERSTITIAL))
        assertEquals(0, r.wrongVerdictsShown)
    }

    // Row 23: repeated wrong turns.
    @Test
    fun `row 23 slow mode at 3 recoveries, restart offer at 5, restart re-anchors at step 0`() {
        val r = runner(Recipes.DISPLAY_FONT, start = 2)
        r.settleOn(Screens.forStep(r.loaded, 2))
        repeat(5) { k ->
            r.tapOther().settleOn(Fx.screen("com.android.settings", Fx.title("Wrong $k"), Fx.row("w$k", "Other $k")))
            r.settleOn(Screens.forStep(r.loaded, 2))
        }
        assertTrue(r.controller.slowMode)
        assertEquals(1, r.effects.count { it == Effect.EnterSlowMode })
        assertEquals(1, r.effects.count { it == Effect.OfferRestart })
        val restart = r.controller.onRestartAccepted()
        assertTrue(restart.contains(Effect.Restart))
        assertEquals(0, r.index)
    }

    @Test
    fun `row 22 slow mode stretches idle timers`() {
        val r = runner(Recipes.DISPLAY_FONT, start = 2)
        r.settleOn(Screens.forStep(r.loaded, 2))
        repeat(3) { k -> r.tapOther().settleOn(Fx.screen("com.android.settings", Fx.title("W$k"), Fx.row("w$k", "O$k"))) }
        r.settleOn(Screens.forStep(r.loaded, 2))
        r.clearEffects()
        r.idle(10_500)
        assertFalse("10s is not enough in slow mode", r.said(Msg.IDLE_REPEAT))
        r.idle(6_000)
        assertTrue(r.said(Msg.IDLE_REPEAT))
    }

    // Rows 24/25: rotation and moving targets hide immediately and never raise wrong-screen.
    @Test
    fun `row 24 and 25 rotation or scroll hides at once and re-evaluates without false alarms`() {
        val r = runner(Recipes.WHATSAPP_FONT, start = 3)
        val portrait = Screens.forStep(r.loaded, 3)
        r.settleOn(portrait)
        val landscape = portrait.copy(snapshotId = 9_999, nodes = portrait.nodes.map { n ->
            n.copy(boundsNorm = listOf(n.boundsNorm[0] * 0.6f, n.boundsNorm[1] * 0.5f, n.boundsNorm[2] * 0.6f, n.boundsNorm[3] * 0.5f))
        })
        val before = r.hideCount
        r.settleOn(landscape)
        r.show(landscape, SettleDetector.EventKind.SCROLL).advance(600)
        assertEquals(before + 2, r.hideCount)
        assertEquals(Verdict.StillHere(ai.saarthi.resolve.ClickAttributor.Attribution.None), r.lastVerdict)
        assertEquals(0, r.wrongVerdictsShown)
    }

    // Row 26: toggles.
    @Test
    fun `row 26 wrong switch says different switch, the right one completes`() {
        val r = runner(Recipes.WIFI, start = 3)
        r.settleOn(Screens.forStep(r.loaded, 3))
        r.tapOther("Notify for public networks").settleOn(Screens.forStep(r.loaded, 3))
        assertTrue(r.said(Msg.DIFFERENT_SWITCH))
        r.tapTarget().settleOn(Screens.forStep(r.loaded, 3, toggleChecked = true))
        assertTrue(r.effects.any { it is Effect.Complete })
    }

    // Row 27: typing.
    @Test
    fun `row 27 typing step advances on non-empty text and never reads sensitive fields`() {
        val type = StepSpec(stepId = "name", caption = "Type a name", speechText = "Type a name", labels = listOf("Name"),
            action = StepAction.TYPE_TEXT, post = PostSpec.TextEntered(null),
            pre = ScreenSpecDto("com.whatsapp", mustHave = listOf(NodeMatcherDto(textAny = listOf("Group name")))))
        val next = StepSpec(stepId = "ok", caption = "Tap OK", speechText = "Tap OK", labels = listOf("OK"))
        val r = ReplayRunner(Recipes.Loaded(listOf(type, next), null, "com.whatsapp"))
        val screen = Fx.screen("com.whatsapp", Fx.row("g", "Group name"), Fx.node("f", cls = "android.widget.EditText", clickable = true), ime = true)
        r.settleOn(screen)
        assertEquals(0, r.index)
        assertFalse("keyboard is expected on a typing step", r.said(Msg.KEYBOARD_HINT))
        val tracker = TextEntryTracker()
        tracker.onTextChanged(nonEmpty = true, isSensitiveField = true, nowMs = 1)
        assertFalse(tracker.lastNonEmpty)
        tracker.onTextChanged(nonEmpty = true, isSensitiveField = false, nowMs = 2)
        r.postContext = PostContext(textEntered = tracker.lastNonEmpty)
        r.show(screen, SettleDetector.EventKind.TEXT).advance(600)
        assertEquals(1, r.index)
    }

    // Row 28: sensitive screens keep the existing retract behaviour.
    @Test
    fun `row 28 password screen is still detected as sensitive`() {
        val raw = listOf(ScreenNormalizer.RawNode(null, null, null, "edit_text", listOf(0.1, 0.4, 0.9, 0.46), clickable = true,
            checked = null, visible = true, isPassword = true))
        assertTrue(SensitiveScreenDetector.evaluate("com.whatsapp", raw).isSensitive)
    }

    // Row 29: stop.
    @Test
    fun `row 29 stop ends the session and later screens produce nothing`() {
        val r = runner(Recipes.WIFI, start = 1)
        r.settleOn(Screens.forStep(r.loaded, 1))
        r.controller.onStop()
        r.clearEffects()
        r.settleOn(Screens.forStep(r.loaded, 3))
        assertTrue(r.effects.isEmpty())
        assertEquals(GuidanceState.Aborted, r.controller.stateMachine.state)
    }

    // No-false-alarm suite.
    @Test
    fun `dynamic content - new messages, clock ticks, ad rotation - never triggers a wrong-screen verdict`() {
        for (recipe in Recipes.ALL) {
            val r = runner(recipe, start = 1)
            val base = Screens.forStep(r.loaded, 1)
            r.settleOn(base)
            repeat(12) { k ->
                val noisy = base.copy(snapshotId = 50_000L + k, nodes = base.nodes + listOf(
                    Fx.node("msg$k", text = "New message $k", rid = "com.app:id/row", clickable = true, b = listOf(0f, 0.5f + k * 0.01f, 1f, 0.56f + k * 0.01f)),
                    Fx.node("clock", text = "10:0$k", b = listOf(0.8f, 0f, 0.95f, 0.03f)),
                    Fx.node("ad", desc = "Ad ${k % 3}", cls = "android.widget.ImageView", b = listOf(0f, 0.9f, 1f, 1f)),
                ))
                r.show(noisy, SettleDetector.EventKind.CONTENT).advance(400)
            }
            assertEquals(recipe, 0, r.wrongVerdictsShown)
            assertEquals(recipe, 1, r.index)
        }
    }

    @Test
    fun `screen is only evaluated once it settles, never mid-transition`() {
        val r = runner(Recipes.WHATSAPP_FONT, start = 1)
        r.show(Screens.forStep(r.loaded, 1)).advance(100)
        r.show(Screens.forStep(r.loaded, 1), SettleDetector.EventKind.CONTENT).advance(100)
        assertTrue("no verdict during the burst", r.verdicts.isEmpty())
        r.advance(400)
        assertEquals(1, r.verdicts.size)
    }

    @Test
    fun `fixture json round-trips a snapshot`() {
        val snap = Screens.forStep(wa, 2)
        val back = ScreenSnapshot.fromJson(org.json.JSONObject(snap.toJson().toString()))
        assertEquals(snap.nodes, back.nodes)
        assertEquals(snap.topWindowKind, back.topWindowKind)
        assertNotNull(back.node("mh0"))
    }

    @Test
    fun `manual jump pins step on unchanged screen until user moves away`() {
        val r = runner(Recipes.WHATSAPP_FONT, start = 1)
        val s1 = Screens.forStep(r.loaded, 1)
        r.settleOn(s1)
        r.controller.onUserJump(3, 1_000L)
        assertEquals(3, r.index)
        // Re-settling on the same screen immediately after Back/Next does not snap back to step 1.
        r.settleOn(s1)
        assertEquals(3, r.index)
    }

    @Test
    fun `slow app 500ms settle after target tap waits rather than failing early`() {
        val r = runner(Recipes.DISPLAY_FONT, start = 1)
        val s1 = Screens.forStep(r.loaded, 1)
        val s2 = Screens.forStep(r.loaded, 2)
        r.settleOn(s1)
        r.tapTarget().show(s1, SettleDetector.EventKind.CLICK).advance(250)
        // Before 500ms total quiet time, screen has not prematurely failed.
        assertEquals(0, r.wrongVerdictsShown)
        r.show(s2, SettleDetector.EventKind.WINDOW_STATE).advance(450)
        assertEquals(2, r.index)
        assertEquals(0, r.wrongVerdictsShown)
    }

    @Test
    fun `GuidanceConfig useV2Verification kill switch defaults true and can toggle cleanly`() {
        val prev = GuidanceConfig.useV2Verification
        try {
            assertTrue(prev)
            GuidanceConfig.useV2Verification = false
            assertFalse(GuidanceConfig.useV2Verification)
        } finally {
            GuidanceConfig.useV2Verification = prev
        }
    }
}
