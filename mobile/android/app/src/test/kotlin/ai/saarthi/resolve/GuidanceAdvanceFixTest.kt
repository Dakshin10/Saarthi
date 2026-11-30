package ai.saarthi.resolve

import ai.saarthi.screen.RedactedElement
import ai.saarthi.screen.RedactedSnapshot
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuidanceAdvanceFixTest {

    private fun snap(pkg: String, elements: List<RedactedElement>): RedactedSnapshot = RedactedSnapshot(
        snapshotId = "s_test",
        packageName = pkg,
        windowClass = null,
        elements = elements,
        truncated = false,
        imeVisible = false,
        uiLocaleGuess = "en",
        signature = "sig_${pkg}_${elements.size}",
    )

    @Test
    fun single_step_open_app_completes_when_app_already_open() {
        val steps = listOf(
            GuidanceStepNavigator.StepSpec(
                stepId = "s1",
                caption = "Open WhatsApp",
                speechText = "Tap WhatsApp to open it.",
                labels = listOf("WhatsApp"),
                expectedPackage = "com.whatsapp",
            ),
        )
        val action = GuidanceStepNavigator.evaluateStepCompletion(
            steps = steps,
            currentIndex = 0,
            foregroundPackage = "com.whatsapp.w4b",
            previousPackage = null,
            snapshot = null,
            currentTargetVisible = true,
        )
        assertEquals(GuidanceStepNavigator.AdvanceAction.Complete, action)
    }

    @Test
    fun open_app_step_advances_into_step2_and_step_engine_stays_in_sync() {
        val steps = listOf(
            GuidanceStepNavigator.StepSpec(
                stepId = "s1",
                caption = "Open WhatsApp",
                speechText = "Open WhatsApp",
                labels = listOf("WhatsApp"),
                expectedPackage = "com.whatsapp",
            ),
            GuidanceStepNavigator.StepSpec(
                stepId = "s2",
                caption = "More options",
                speechText = "Tap More options",
                labels = listOf("More options"),
                regionHint = "top_right",
            ),
            GuidanceStepNavigator.StepSpec(
                stepId = "s3",
                caption = "Settings",
                speechText = "Tap Settings",
                labels = listOf("Settings"),
            ),
        )
        val engine = StepEngine(steps)
        val action = GuidanceStepNavigator.evaluateStepCompletion(
            steps = steps,
            currentIndex = 0,
            foregroundPackage = "com.whatsapp",
            previousPackage = "ai.saarthi",
            snapshot = null,
            currentTargetVisible = true,
        )
        assertEquals(GuidanceStepNavigator.AdvanceAction.JumpTo(1), action)
        engine.jumpToIndex((action as GuidanceStepNavigator.AdvanceAction.JumpTo).index)
        assertEquals(1, engine.currentIndex)

        // Clicking Step 2 must advance to Step 3 (index 2), never rewind back to 1
        assertTrue(engine.advance())
        assertEquals(2, engine.currentIndex)
    }

    @Test
    fun postcondition_any_of_labels_waits_while_target_still_visible_then_advances() {
        val post = PostconditionEvaluator.fromJson(
            JSONObject("""{"any_of_labels":["Account","Chats"],"package":"com.whatsapp"}"""),
        )
        val step = GuidanceStepNavigator.StepSpec(
            stepId = "s3",
            caption = "Settings",
            speechText = "Tap Settings",
            labels = listOf("Settings"),
            expectedAfter = post,
        )
        val nextStep = GuidanceStepNavigator.StepSpec(
            stepId = "s4",
            caption = "Chats",
            speechText = "Tap Chats",
            labels = listOf("Chats"),
        )
        val s = snap(
            "com.whatsapp",
            listOf(
                RedactedElement("e0", "Settings", null, null, "text", listOf(0.5f, 0.2f, 0.9f, 0.3f), "top_right", true, true),
                RedactedElement("e1", "Chats", null, null, "text", listOf(0.1f, 0.9f, 0.3f, 0.98f), "bottom_left", true, true),
            ),
        )
        // Still visible -> do NOT jump prematurely
        val whileVisible = GuidanceStepNavigator.evaluateStepCompletion(
            steps = listOf(step, nextStep),
            currentIndex = 0,
            foregroundPackage = "com.whatsapp",
            previousPackage = "com.whatsapp",
            snapshot = s,
            currentTargetVisible = true,
        )
        assertEquals(GuidanceStepNavigator.AdvanceAction.Stay, whileVisible)

        // Settings gone and Chats screen active -> advance to next step
        val afterTap = GuidanceStepNavigator.evaluateStepCompletion(
            steps = listOf(step, nextStep),
            currentIndex = 0,
            foregroundPackage = "com.whatsapp",
            previousPackage = "com.whatsapp",
            snapshot = s,
            currentTargetVisible = false,
        )
        assertEquals(GuidanceStepNavigator.AdvanceAction.JumpTo(1), afterTap)
    }

    @Test
    fun final_step_completes_via_row_subtitle_and_checked_element_state() {
        val rowPost = PostconditionEvaluator.fromJson(
            JSONObject("""{"row_subtitle":{"row_label_any":["Font size"],"subtitle_any":["Large"]},"package":"com.whatsapp"}"""),
        )
        val finalFontStep = GuidanceStepNavigator.StepSpec(
            stepId = "s6",
            caption = "Large",
            speechText = "Select Large",
            labels = listOf("Large"),
            expectedAfter = rowPost,
        )
        val completedSnap = snap(
            "com.whatsapp",
            listOf(
                RedactedElement("e0", "Font size", null, null, "text", listOf(0.1f, 0.3f, 0.8f, 0.38f), "middle_left", true, true),
                RedactedElement("e1", "Large", null, null, "text", listOf(0.1f, 0.38f, 0.8f, 0.42f), "middle_left", false, true),
            ),
        )
        assertEquals(
            GuidanceStepNavigator.AdvanceAction.Complete,
            GuidanceStepNavigator.evaluateStepCompletion(
                steps = listOf(finalFontStep),
                currentIndex = 0,
                foregroundPackage = "com.whatsapp",
                previousPackage = "com.whatsapp",
                snapshot = completedSnap,
                currentTargetVisible = false,
            ),
        )

        val switchPost = PostconditionEvaluator.fromJson(
            JSONObject("""{"element_state":{"label_any":["Wi-Fi"],"role":"switch","checked":true},"package":"com.android.settings"}"""),
        )
        val uncheckedSnap = snap(
            "com.android.settings",
            listOf(
                RedactedElement("e0", "Wi-Fi", null, null, "switch", listOf(0.1f, 0.2f, 0.9f, 0.3f), "top_center", true, true, checked = false),
            ),
        )
        val checkedSnap = snap(
            "com.android.settings",
            listOf(
                RedactedElement("e0", "Wi-Fi", null, null, "switch", listOf(0.1f, 0.2f, 0.9f, 0.3f), "top_center", true, true, checked = true),
            ),
        )
        assertFalse(PostconditionEvaluator.evaluate(switchPost!!, uncheckedSnap))
        assertTrue(PostconditionEvaluator.evaluate(switchPost, checkedSnap))
    }

    @Test
    fun click_matching_handles_recent_bounds_subtree_ids_and_row_switches() {
        val step = GuidanceStepNavigator.StepSpec(
            caption = "Font size",
            speechText = "Tap Font size",
            labels = listOf("Font size"),
            viewIdHints = listOf("pref_font_size"),
        )
        // Window transition cleared activeTargetBounds, but recentTargetBounds is still valid
        assertTrue(
            GuidanceStepNavigator.matchesClick(
                step = step,
                click = GuidanceStepNavigator.ClickInput(
                    clickedTexts = emptyList(),
                    clickedViewIds = emptyList(),
                    clickBounds = GuidanceStepNavigator.RectBox(100f, 300f, 800f, 400f),
                ),
                activeTargetBounds = null,
                recentTargetBounds = GuidanceStepNavigator.RectBox(100f, 300f, 800f, 400f),
            ),
        )
        // Subtree viewId from child inside container
        assertTrue(
            GuidanceStepNavigator.matchesClick(
                step = step,
                click = GuidanceStepNavigator.ClickInput(
                    clickedTexts = emptyList(),
                    clickedViewIds = listOf("com.whatsapp:id/pref_font_size"),
                    clickBounds = null,
                ),
                activeTargetBounds = null,
                recentTargetBounds = null,
            ),
        )
        // Switch tap on right side of same horizontal row
        val switchStep = GuidanceStepNavigator.StepSpec(
            caption = "Wi-Fi",
            speechText = "Turn on Wi-Fi",
            labels = listOf("Wi-Fi"),
            roles = listOf("switch"),
        )
        assertTrue(
            GuidanceStepNavigator.matchesClick(
                step = switchStep,
                click = GuidanceStepNavigator.ClickInput(
                    clickedTexts = listOf("OFF"),
                    clickedViewIds = listOf("android:id/switch_widget"),
                    clickBounds = GuidanceStepNavigator.RectBox(900f, 410f, 1020f, 480f),
                ),
                activeTargetBounds = GuidanceStepNavigator.RectBox(48f, 405f, 500f, 485f),
                recentTargetBounds = null,
            ),
        )
    }

    @Test
    fun overflow_fallback_ignores_non_menu_top_right_icons() {
        val searchIcon = RedactedElement(
            id = "e0",
            text = null,
            contentDesc = "Search",
            viewId = "com.whatsapp:id/menuitem_search",
            role = "image_button",
            boundsNorm = listOf(0.75f, 0.04f, 0.85f, 0.10f),
            region = "top_right",
            clickable = true,
            visible = true,
        )
        val overflowIcon = RedactedElement(
            id = "e1",
            text = null,
            contentDesc = "More options",
            viewId = "com.whatsapp:id/menuitem_overflow",
            role = "image_button",
            boundsNorm = listOf(0.90f, 0.04f, 0.99f, 0.10f),
            region = "top_right",
            clickable = true,
            visible = true,
        )
        assertFalse(GuidanceStepNavigator.isOverflowFallbackCandidate(searchIcon))
        assertTrue(GuidanceStepNavigator.isOverflowFallbackCandidate(overflowIcon))
    }

    @Test
    fun multi_step_skip_ahead_jumps_to_deep_visible_step_and_respects_safety() {
        val steps = listOf(
            GuidanceStepNavigator.StepSpec(stepId = "s2", caption = "More", speechText = "More", labels = listOf("More options")),
            GuidanceStepNavigator.StepSpec(stepId = "s3", caption = "Settings", speechText = "Settings", labels = listOf("Settings")),
            GuidanceStepNavigator.StepSpec(stepId = "s4", caption = "Chats", speechText = "Chats", labels = listOf("Chats")),
            GuidanceStepNavigator.StepSpec(stepId = "s5", caption = "Font size", speechText = "Font size", labels = listOf("Font size")),
        )
        val chatsScreen = snap(
            "com.whatsapp",
            listOf(
                RedactedElement("e0", "Font size", null, null, "text", listOf(0.1f, 0.4f, 0.8f, 0.5f), "middle_left", true, true),
            ),
        )
        assertEquals(
            3,
            GuidanceStepNavigator.findSkipAheadIndex(steps, currentIndex = 0, visibleSnap = chatsScreen),
        )
    }

    @Test
    fun top_right_overflow_fallback_picks_rightmost_compact_icon_when_unlabeled() {
        val whatsappUi = snap(
            "com.whatsapp",
            listOf(
                // Wide Search bar spanning across upper portion -> must NOT be chosen
                RedactedElement(
                    id = "e0",
                    text = "Ask Meta AI or Search",
                    contentDesc = null,
                    viewId = "com.whatsapp:id/my_search_bar",
                    role = "edit_text",
                    boundsNorm = listOf(0.03f, 0.08f, 0.97f, 0.14f),
                    region = "top_center",
                    clickable = true,
                    visible = true,
                ),
                // Camera icon left of overflow
                RedactedElement(
                    id = "e1",
                    text = null,
                    contentDesc = "Camera",
                    viewId = null,
                    role = "image_button",
                    boundsNorm = listOf(0.86f, 0.04f, 0.92f, 0.09f),
                    region = "top_right",
                    clickable = true,
                    visible = true,
                ),
                // Rightmost unlabeled overflow icon (⋮)
                RedactedElement(
                    id = "e2",
                    text = null,
                    contentDesc = null,
                    viewId = null,
                    role = "image_button",
                    boundsNorm = listOf(0.93f, 0.04f, 0.99f, 0.09f),
                    region = "top_right",
                    clickable = true,
                    visible = true,
                ),
            ),
        )
        assertEquals(2, GuidanceStepNavigator.resolveTopRightOverflowFallback(whatsappUi))
    }

    @Test
    fun wrongScreenDiagnosisClassifiesBacktrackLeftAppDialogAndWrongSubScreen() {
        val steps = listOf(
            GuidanceStepNavigator.StepSpec(
                stepId = "s1",
                caption = "Open WhatsApp",
                speechText = "Open WhatsApp",
                labels = listOf("WhatsApp"),
                expectedPackage = "com.whatsapp",
            ),
            GuidanceStepNavigator.StepSpec(
                stepId = "s2",
                caption = "Tap More options",
                speechText = "Tap More options",
                labels = listOf("More options"),
                regionHint = "top_right",
            ),
            GuidanceStepNavigator.StepSpec(
                stepId = "s3",
                caption = "Tap Settings",
                speechText = "Tap Settings",
                labels = listOf("Settings"),
            ),
            GuidanceStepNavigator.StepSpec(
                stepId = "s4",
                caption = "Tap Chats",
                speechText = "Tap Chats",
                labels = listOf("Chats"),
            ),
        )

        // 1. User returned to Settings menu while on step s4 -> backtrack to s3 ("Tap Settings")
        val settingsMenuSnap = snap(
            "com.whatsapp",
            listOf(
                RedactedElement("e0", "Settings", null, null, "text", listOf(0.5f, 0.25f, 0.95f, 0.33f), "top_right", true, true),
                RedactedElement("e1", "Linked devices", null, null, "text", listOf(0.5f, 0.15f, 0.95f, 0.23f), "top_right", true, true),
            ),
        )
        val backDiag = GuidanceStepNavigator.diagnoseWrongScreen(steps, 3, "com.whatsapp", settingsMenuSnap)
        assertTrue(backDiag is GuidanceStepNavigator.WrongScreenDiagnosis.BacktrackedToStep)
        assertEquals(2, (backDiag as GuidanceStepNavigator.WrongScreenDiagnosis.BacktrackedToStep).stepIndex)

        // 2. User tapped wrong sub-screen ("Starred messages") with a Back arrow at top_left
        val starredSnap = snap(
            "com.whatsapp",
            listOf(
                RedactedElement("e0", null, "Navigate up", null, "image_button", listOf(0.02f, 0.04f, 0.14f, 0.10f), "top_left", true, true),
                RedactedElement("e1", "Starred messages", null, null, "text", listOf(0.18f, 0.05f, 0.70f, 0.09f), "top_center", false, true),
            ),
        )
        val subDiag = GuidanceStepNavigator.diagnoseWrongScreen(steps, 3, "com.whatsapp", starredSnap)
        assertTrue(subDiag is GuidanceStepNavigator.WrongScreenDiagnosis.WrongSubScreen)
        val wrongSub = subDiag as GuidanceStepNavigator.WrongScreenDiagnosis.WrongSubScreen
        assertEquals("Starred messages", wrongSub.detectedHeader)
        assertEquals("e0", wrongSub.backElementId)

        // 3. User left WhatsApp to launcher -> LeftTargetApp
        val launcherSnap = snap("com.sec.android.app.launcher", emptyList())
        val leftDiag = GuidanceStepNavigator.diagnoseWrongScreen(steps, 3, "com.whatsapp", launcherSnap)
        assertTrue(leftDiag is GuidanceStepNavigator.WrongScreenDiagnosis.LeftTargetApp)
        assertEquals("com.whatsapp", (leftDiag as GuidanceStepNavigator.WrongScreenDiagnosis.LeftTargetApp).expectedPackage)

        // 4. Blocking popup dialog -> UnexpectedDialog
        val dialogSnap = snap(
            "com.whatsapp",
            listOf(
                RedactedElement("e0", "Later", null, null, "button", listOf(0.2f, 0.6f, 0.45f, 0.68f), "bottom_left", true, true),
            ),
        )
        val dialogDiag = GuidanceStepNavigator.diagnoseWrongScreen(steps, 3, "com.whatsapp", dialogSnap)
        assertTrue(dialogDiag is GuidanceStepNavigator.WrongScreenDiagnosis.UnexpectedDialog)
        assertEquals("e0", (dialogDiag as GuidanceStepNavigator.WrongScreenDiagnosis.UnexpectedDialog).dismissElementId)
    }
}
