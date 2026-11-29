package ai.saarthi.resolve

import ai.saarthi.accessibility.EventDebouncer
import ai.saarthi.net.model.DirectiveDto
import ai.saarthi.net.model.TargetSpecDto
import ai.saarthi.overlay.CardPlacement
import ai.saarthi.overlay.GuidedStrings
import ai.saarthi.screen.RedactedElement
import ai.saarthi.screen.RedactedSnapshot
import ai.saarthi.session.SessionCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GuidanceAndOverlayTest {

    @Test
    fun stepResolver_does_not_match_labels_inside_larger_words() {
        fun snapshotWith(text: String) = RedactedSnapshot(
            snapshotId = "s1",
            packageName = "com.example",
            windowClass = null,
            elements = listOf(
                RedactedElement("e0", text, null, null, "text", listOf(0f, 0f, 1f, 1f), "middle_center", true, true),
            ),
            truncated = false,
            imeVisible = false,
            uiLocaleGuess = "en",
            signature = "sig",
        )

        val booking = StepResolver.resolve(TargetSpecDto(labels = listOf("ok")), snapshotWith("booking"))
        val notifications = StepResolver.resolve(TargetSpecDto(labels = listOf("on")), snapshotWith("notifications"))
        assertEquals(StepResolver.Status.NOT_FOUND, booking.status)
        assertEquals(StepResolver.Status.NOT_FOUND, notifications.status)
        assertEquals(0.10f, booking.score, 0.001f)
        assertEquals(0.10f, notifications.score, 0.001f)
    }

    @Test
    fun stepResolver_matches_tamil_recipe_label_with_combining_marks() {
        val tamilMoreOptions = "மேலும் விருப்பங்கள்" // font_size_v2.json
        val snapshot = RedactedSnapshot(
            snapshotId = "s1",
            packageName = "com.whatsapp",
            windowClass = null,
            elements = listOf(
                RedactedElement(
                    "e0", "திறக்க $tamilMoreOptions இப்போது", null, null, "text",
                    listOf(0f, 0f, 1f, 1f), "middle_center", true, true,
                ),
            ),
            truncated = false,
            imeVisible = false,
            uiLocaleGuess = "ta",
            signature = "sig",
        )

        val result = StepResolver.resolve(TargetSpecDto(labels = listOf(tamilMoreOptions), roles = listOf("text")), snapshot)

        assertEquals(StepResolver.Status.RESOLVED, result.status)
        assertEquals("e0", result.elementId)
    }

    @Test
    fun stepResolver_resolves_unique_target_and_flags_duplicate_labels_ambiguous() {
        val snap = RedactedSnapshot(
            snapshotId = "s1",
            packageName = "com.whatsapp",
            windowClass = null,
            elements = listOf(
                RedactedElement("e0", "Settings", null, null, "text", listOf(0.1f, 0.2f, 0.8f, 0.3f), "middle_left", true, true),
                RedactedElement("e1", "Settings", null, null, "text", listOf(0.1f, 0.4f, 0.8f, 0.5f), "middle_left", true, true),
            ),
            truncated = false,
            imeVisible = false,
            uiLocaleGuess = "en",
            signature = "abc",
        )
        val amb = StepResolver.resolve(TargetSpecDto(labels = listOf("Settings")), snap)
        assertEquals(StepResolver.Status.AMBIGUOUS, amb.status)

        val uniqueSnap = snap.copy(elements = listOf(snap.elements[0]))
        val res = StepResolver.resolve(TargetSpecDto(labels = listOf("Settings"), roles = listOf("text")), uniqueSnap)
        assertEquals(StepResolver.Status.RESOLVED, res.status)
        assertEquals("e0", res.elementId)

        // WhatsApp 3-dots overflow button with viewId hint + regionHint
        val waSnap = snap.copy(
            elements = listOf(
                RedactedElement("e0", null, "More options", "com.whatsapp:id/menuitem_overflow", "image_button", listOf(0.9f, 0.04f, 0.99f, 0.1f), "top_right", true, true),
            )
        )
        val overflowRes = StepResolver.resolve(
            TargetSpecDto(
                labels = listOf("More options", "Menu"),
                viewIdHints = listOf("menuitem_overflow", "overflow"),
                roles = listOf("image_button", "button"),
                regionHint = "top_right",
            ),
            waSnap,
        )
        assertEquals(StepResolver.Status.RESOLVED, overflowRes.status)
        assertEquals("e0", overflowRes.elementId)
    }

    @Test
    fun sessionCoordinator_enforces_transitions_stale_ids_and_g6_propose_action() {
        val coord = SessionCoordinator()
        coord.startSession("sess_1")
        coord.onSnapshotUpdated("snap_10")

        // Stale snapshotId rejected (C14 / G5)
        val staleGuide = DirectiveDto.GuideStep("snap_9", "s1", 1, 2, "e0", "Tap", "Tap", 1)
        assertFalse(coord.acceptDirective(1, staleGuide))

        val freshGuide = DirectiveDto.GuideStep("snap_10", "s1", 1, 2, "e0", "Tap", "Tap", 1)
        assertTrue(coord.acceptDirective(1, freshGuide))

        // G6: PROPOSE_ACTION requires local YES, OPEN_APP, and user-authorized package
        val openApp = DirectiveDto.ProposeAction("OPEN_APP", "com.whatsapp", "Open?", "Open WhatsApp?")
        assertFalse(coord.acceptDirective(2, openApp))
        coord.authorizePackage("com.whatsapp")
        coord.onLocalYes()
        assertTrue(coord.acceptDirective(2, openApp))

        val badAction = DirectiveDto.ProposeAction("TAP", "com.whatsapp", "Tap?", "Tap?")
        coord.onLocalYes()
        assertFalse(coord.acceptDirective(3, badAction))
    }

    @Test
    fun cardPlacement_never_intersects_target_plus_24dp_and_falls_back_to_pill() {
        val pTop = CardPlacement.compute(
            screenWidth = 1080f,
            screenHeight = 2400f,
            target = CardPlacement.RectF(100f, 100f, 900f, 200f),
            cardHeight = 300f,
        )
        assertEquals(CardPlacement.Position.BOTTOM, pTop.position)

        val pTiny = CardPlacement.compute(
            screenWidth = 400f,
            screenHeight = 400f,
            target = CardPlacement.RectF(0f, 50f, 400f, 350f),
            cardHeight = 300f,
        )
        assertEquals(CardPlacement.Position.PILL_TOP, pTiny.position)
    }

    @Test
    fun coordinateMapping_handles_statusBar_cutout_gestureNav_and_windowOffsets() {
        val insets = CardPlacement.Insets(
            statusBarTop = 96f,
            cutoutTop = 112f,
            cutoutLeft = 48f,
            cutoutRight = 0f,
            gestureBottom = 64f,
        )
        val nodeInScreen = CardPlacement.RectF(120f, 300f, 320f, 420f)

        // Fullscreen window at (0, 0) preserves raw screen coordinates (no status bar drift)
        val mappedFull = CardPlacement.mapScreenRectToOverlay(nodeInScreen, overlayOriginX = 0f, overlayOriginY = 0f)
        assertEquals(120f, mappedFull.left, 0.01f)
        assertEquals(300f, mappedFull.top, 0.01f)

        val safeFull = CardPlacement.computeSafeBounds(
            screenWidth = 1080f,
            screenHeight = 2400f,
            overlayOriginX = 0f,
            overlayOriginY = 0f,
            insets = insets,
        )
        assertEquals(48f, safeFull.left, 0.01f)
        assertEquals(112f, safeFull.top, 0.01f)
        assertEquals(1080f, safeFull.right, 0.01f)
        assertEquals(2336f, safeFull.bottom, 0.01f)

        // Shifted OEM / split-screen overlay window anchored below cutout/status bar at (48, 112)
        val mappedShifted = CardPlacement.mapScreenRectToOverlay(nodeInScreen, overlayOriginX = 48f, overlayOriginY = 112f)
        assertEquals(72f, mappedShifted.left, 0.01f)
        assertEquals(188f, mappedShifted.top, 0.01f)

        val safeShifted = CardPlacement.computeSafeBounds(
            screenWidth = 1080f,
            screenHeight = 2400f,
            overlayOriginX = 48f,
            overlayOriginY = 112f,
            insets = insets,
        )
        assertEquals(0f, safeShifted.left, 0.01f)
        assertEquals(0f, safeShifted.top, 0.01f)
        assertEquals(1032f, safeShifted.right, 0.01f)
        assertEquals(2224f, safeShifted.bottom, 0.01f)
    }

    @Test
    fun bannerPlacement_starts_top_flips_bottom_on_collision_and_returns_top() {
        val insets = CardPlacement.Insets(statusBarTop = 80f, gestureBottom = 60f)

        // Step 1: Target sits in middle -> banner stays TOP below status bar
        val topStep = CardPlacement.computeBannerPlacement(
            screenWidth = 1080f,
            screenHeight = 2400f,
            targetInScreen = CardPlacement.RectF(100f, 900f, 400f, 1100f),
            bannerHeight = 280f,
            insets = insets,
            horizontalMarginPx = 36f,
        )
        assertEquals(CardPlacement.Position.TOP, topStep.position)
        assertTrue(topStep.cardRect.top >= 80f)
        assertEquals(36f, topStep.cardRect.left, 0.01f)
        assertEquals(1044f, topStep.cardRect.right, 0.01f)

        // Step 2: Target is top-right ⋮ menu colliding with top banner -> flips cleanly to BOTTOM
        val collidingStep = CardPlacement.computeBannerPlacement(
            screenWidth = 1080f,
            screenHeight = 2400f,
            targetInScreen = CardPlacement.RectF(940f, 110f, 1060f, 230f),
            bannerHeight = 280f,
            insets = insets,
            horizontalMarginPx = 36f,
        )
        assertEquals(CardPlacement.Position.BOTTOM, collidingStep.position)
        assertTrue(collidingStep.cardRect.bottom <= 2340f)

        // Step 3: Next target sits lower -> banner returns to TOP
        val nextStep = CardPlacement.computeBannerPlacement(
            screenWidth = 1080f,
            screenHeight = 2400f,
            targetInScreen = CardPlacement.RectF(100f, 1200f, 900f, 1320f),
            bannerHeight = 280f,
            insets = insets,
            horizontalMarginPx = 36f,
        )
        assertEquals(CardPlacement.Position.TOP, nextStep.position)
    }

    @Test
    fun chooseArrowSide_places_on_side_with_most_free_space_on_all_four_edges_without_clipping() {
        val safe = CardPlacement.RectF(0f, 100f, 1080f, 2300f)
        val topBanner = CardPlacement.RectF(24f, 108f, 1056f, 420f)
        val arrowSize = 120f
        val gap = 24f

        // High target near banner -> plenty of space BELOW
        val highTarget = CardPlacement.RectF(400f, 500f, 680f, 620f)
        val belowPick = CardPlacement.chooseArrowSide(safe, highTarget, topBanner, arrowSize, gap)
        assertEquals(CardPlacement.ArrowSide.BELOW, belowPick.side)
        assertTrue(belowPick.bounds.top >= highTarget.bottom)

        // Target near bottom nav bar -> plenty of space ABOVE
        val lowTarget = CardPlacement.RectF(400f, 2100f, 680f, 2240f)
        val abovePick = CardPlacement.chooseArrowSide(safe, lowTarget, topBanner, arrowSize, gap)
        assertEquals(CardPlacement.ArrowSide.ABOVE, abovePick.side)
        assertTrue(abovePick.bounds.bottom <= lowTarget.top)

        // Tall edge target on far right in tight vertical band -> LEFT has most free space
        val rightEdgeTarget = CardPlacement.RectF(900f, 100f, 1070f, 2290f)
        val leftPick = CardPlacement.chooseArrowSide(safe, rightEdgeTarget, bannerRect = null, arrowSize, gap)
        assertEquals(CardPlacement.ArrowSide.LEFT, leftPick.side)
        assertTrue(leftPick.bounds.left >= safe.left && leftPick.bounds.right <= rightEdgeTarget.left)

        // Tall edge target on far left -> RIGHT has most free space
        val leftEdgeTarget = CardPlacement.RectF(10f, 100f, 180f, 2290f)
        val rightPick = CardPlacement.chooseArrowSide(safe, leftEdgeTarget, bannerRect = null, arrowSize, gap)
        assertEquals(CardPlacement.ArrowSide.RIGHT, rightPick.side)
        assertTrue(rightPick.bounds.right <= safe.right && rightPick.bounds.left >= leftEdgeTarget.right)
    }

    @Test
    fun eventDebouncer_enforces_150ms_debounce_and_ignores_saarthi_package() {
        val debouncer = EventDebouncer(windowDebounceMs = 150L, contentDebounceMs = 150L)

        assertFalse(debouncer.shouldProcess("ai.saarthi", isWindowStateChange = false, nowMs = 1000L))
        assertTrue(debouncer.shouldProcess("com.whatsapp", isWindowStateChange = false, nowMs = 1000L))
        assertFalse(debouncer.shouldProcess("com.whatsapp", isWindowStateChange = false, nowMs = 1100L))
        assertTrue(debouncer.shouldProcess("com.whatsapp", isWindowStateChange = false, nowMs = 1150L))

        val first = debouncer.scheduleTrailing("com.whatsapp", delayMs = 150L, nowMs = 2000L)
        assertNotNull(first)
        val second = debouncer.scheduleTrailing("com.whatsapp", delayMs = 150L, nowMs = 2060L)
        assertNotNull(second)
        assertNull(debouncer.scheduleTrailing("ai.saarthi", delayMs = 150L, nowMs = 2070L))

        // Stale first token is rejected; latest second token fires only once 150ms elapses after 2060ms
        assertFalse(debouncer.shouldExecuteTrailing(first!!.first, nowMs = 2200L))
        assertFalse(debouncer.shouldExecuteTrailing(second!!.first, nowMs = 2200L))
        assertTrue(debouncer.shouldExecuteTrailing(second.first, nowMs = 2210L))
    }

    @Test
    fun guidedStateMachine_handles_advance_back_wrongTap_missing_idle_hold_and_stop() {
        val coord = SessionCoordinator()
        coord.startGuidedFlow(stepTotal = 3)
        assertEquals(0, coord.guidedStepIndex)
        assertEquals(SessionCoordinator.State.WAITING_FOR_USER, coord.currentState)

        // Advance step 0 -> 1
        assertTrue(coord.advanceGuidedStep())
        assertEquals(1, coord.guidedStepIndex)

        // Idle 15s escalates pulse once per step
        assertTrue(coord.onIdle15s())
        assertTrue(coord.strongPulseActive)
        assertFalse(coord.onIdle15s())

        // Wrong tap recovers smoothly back to WAITING_FOR_USER
        assertEquals(SessionCoordinator.State.WAITING_FOR_USER, coord.onWrongTap())
        assertEquals(1, coord.wrongTapCount)
        assertFalse(coord.strongPulseActive)

        // Missing target -> RECOVERING -> found -> WAITING_FOR_USER
        assertEquals(SessionCoordinator.State.RECOVERING, coord.onTargetMissing())
        assertTrue(coord.targetMissingActive)
        coord.onTargetFound()
        assertFalse(coord.targetMissingActive)
        assertEquals(SessionCoordinator.State.WAITING_FOR_USER, coord.currentState)

        // Back button returns to step 0
        assertTrue(coord.goBackGuidedStep())
        assertEquals(0, coord.guidedStepIndex)
        assertFalse(coord.goBackGuidedStep())

        // Sensitive screen enters HOLD and clears back on exit
        assertEquals(SessionCoordinator.State.SENSITIVE_HOLD, coord.onSensitiveHold(true))
        assertEquals(SessionCoordinator.State.WAITING_FOR_USER, coord.onSensitiveHold(false))

        // Finish remaining steps -> DONE
        assertTrue(coord.advanceGuidedStep()) // 0 -> 1
        assertTrue(coord.advanceGuidedStep()) // 1 -> 2
        assertFalse(coord.advanceGuidedStep()) // 2 -> DONE
        assertEquals(SessionCoordinator.State.DONE, coord.currentState)

        coord.stopGuidedFlow()
        assertEquals(SessionCoordinator.State.IDLE, coord.currentState)
    }

    @Test
    fun guidedStrings_stay_single_language_and_concise() {
        val langs = listOf("en", "ta", "hi")
        for (lang in langs) {
            val strings = listOf(
                GuidedStrings.wrongTap(lang),
                GuidedStrings.targetMissing(lang),
                GuidedStrings.scrollDown(lang),
                GuidedStrings.scrollUp(lang),
                GuidedStrings.sensitiveHold(lang),
                GuidedStrings.defaultDone(lang),
                GuidedStrings.listening(lang),
                GuidedStrings.thinking(lang),
                GuidedStrings.didntCatch(lang),
                GuidedStrings.micOff(lang),
                GuidedStrings.stopped(lang),
                GuidedStrings.resumed(lang),
                GuidedStrings.circleHint(lang),
                GuidedStrings.circleNeedsVision(lang),
                GuidedStrings.circleNothingFound(lang),
                GuidedStrings.circleAsk(lang),
                GuidedStrings.circleBlocked(lang),
                GuidedStrings.wisprUnavailable(lang),
                GuidedStrings.androidSpeechUnavailable(lang),
            )
            for (s in strings) {
                assertTrue(s.isNotBlank())
                assertTrue("Expected <=15 words for '$s'", s.split(Regex("\\s+")).size <= 15)
            }
        }
    }

    @Test
    fun sessionCoordinator_turnId_invalidates_stale_in_flight_work() {
        val coord = SessionCoordinator()
        coord.startSession("sess_turn")
        val t1 = coord.newTurn()
        assertTrue(coord.isCurrentTurn(t1))

        val t2 = coord.newTurn()
        assertTrue(t2 > t1)
        assertFalse(coord.isCurrentTurn(t1))
        assertTrue(coord.isCurrentTurn(t2))

        // stopGuidedFlow and endSession invalidate any in-flight turn
        coord.stopGuidedFlow()
        assertFalse(coord.isCurrentTurn(t2))

        val t3 = coord.newTurn()
        assertTrue(coord.isCurrentTurn(t3))
        coord.endSession()
        assertFalse(coord.isCurrentTurn(t3))
    }

    @Test
    fun sessionCoordinator_openApp_only_launches_user_named_package() {
        val coord = SessionCoordinator()
        coord.startSession("sess_auth")
        coord.authorizePackagesForRequest(
            userRequest = "increase whatsapp font size",
            aliasToPackage = mapOf(
                "whatsapp" to "com.whatsapp",
                "settings" to "com.android.settings",
            ),
        )

        // User named WhatsApp -> com.whatsapp is allowed after local YES
        val allowed = DirectiveDto.ProposeAction("OPEN_APP", "com.whatsapp", "Open?", "Open WhatsApp?")
        coord.onLocalYes()
        assertTrue(coord.acceptDirective(1, allowed))

        // User did NOT name Settings or Uber -> rejected even with local YES
        val unrequestedSettings = DirectiveDto.ProposeAction("OPEN_APP", "com.android.settings", "Open?", "Open Settings?")
        coord.onLocalYes()
        assertFalse(coord.acceptDirective(2, unrequestedSettings))

        val unrequestedUber = DirectiveDto.ProposeAction("OPEN_APP", "com.ubercab", "Open?", "Open Uber?")
        coord.onLocalYes()
        assertFalse(coord.acceptDirective(3, unrequestedUber))

        // Empty request authorizes nothing
        coord.startSession("sess_empty")
        coord.authorizePackagesForRequest("", mapOf("whatsapp" to "com.whatsapp"))
        coord.onLocalYes()
        assertFalse(coord.acceptDirective(1, allowed))
    }

    @Test
    fun postconditionEvaluator_checks_element_checked_state() {
        val elOff = RedactedElement("e0", "Wi-Fi", null, null, "switch", listOf(0f, 0f, 1f, 0.1f), "top_right", true, true, checked = false)
        val elOn = elOff.copy(checked = true)
        val snapOff = RedactedSnapshot("s1", "com.android.settings", null, listOf(elOff), false, false, "en", "sig1")
        val snapOn = snapOff.copy(elements = listOf(elOn))

        val wantChecked = PostconditionEvaluator.Postcondition.ElementState(
            labelAny = listOf("Wi-Fi"),
            role = "switch",
            checked = true,
            packageName = "com.android.settings",
        )
        assertFalse(PostconditionEvaluator.evaluate(wantChecked, snapOff))
        assertTrue(PostconditionEvaluator.evaluate(wantChecked, snapOn))
    }
}
