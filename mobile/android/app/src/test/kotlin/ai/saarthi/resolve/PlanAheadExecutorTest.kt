package ai.saarthi.resolve

import ai.saarthi.net.model.DirectiveDto
import ai.saarthi.net.model.StreamMessageDto
import ai.saarthi.net.model.TargetSpecDto
import ai.saarthi.screen.RedactedElement
import ai.saarthi.screen.RedactedSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanAheadExecutorTest {

    private fun snap(
        id: String,
        pkg: String,
        sig: String,
        elId: String,
        label: String,
    ) = RedactedSnapshot(
        snapshotId = id,
        packageName = pkg,
        windowClass = null,
        elements = listOf(
            RedactedElement(
                id = elId,
                text = label,
                contentDesc = null,
                viewId = null,
                role = "button",
                boundsNorm = listOf(0.1f, 0.2f, 0.9f, 0.3f),
                region = "middle_center",
                clickable = true,
                visible = true,
            ),
        ),
        truncated = false,
        imeVisible = false,
        uiLocaleGuess = "en",
        signature = sig,
    )

    @Test
    fun advances_through_known_plan_locally_and_reports_in_background() {
        val reportedScreens = mutableListOf<String>()
        val reportedTaps = mutableListOf<String>()
        var serverIntervened = false

        val executor = PlanAheadExecutor(
            onBackgroundReportScreen = { s, _ -> reportedScreens.add(s.snapshotId) },
            onBackgroundReportTap = { stepId, _, _ -> reportedTaps.add(stepId) },
            onServerIntervention = { serverIntervened = true },
        )

        executor.loadPlan(
            listOf(
                PlanAheadExecutor.PlanStep(
                    stepId = "k1",
                    targetSpec = TargetSpecDto(labels = listOf("More options")),
                    instructionsByLang = mapOf("en" to "Tap More options", "ta" to "மேலும் விருப்பங்களைத் தட்டவும்"),
                    defaultSpeech = "Tap More options",
                    defaultCaption = "More options",
                    ttsAudioUrl = "https://cdn.example/k1.mp3",
                    expectedAfterSignature = "sig_menu",
                ),
                PlanAheadExecutor.PlanStep(
                    stepId = "k2",
                    targetSpec = TargetSpecDto(labels = listOf("Settings")),
                    instructionsByLang = mapOf("en" to "Tap Settings", "ta" to "Settings-ஐத் தட்டவும்"),
                    defaultSpeech = "Tap Settings",
                    defaultCaption = "Settings",
                    ttsAudioUrl = "https://cdn.example/k2.mp3",
                    expectedAfterSignature = "sig_settings",
                ),
            ),
        )

        // Screen 1: resolves k1 target e0
        val st1 = executor.onScreenUpdated(snap("s1", "com.whatsapp", "sig_home", "e0", "More options"), "ta")!!
        assertEquals(1, st1.stepIndex)
        assertEquals("e0", st1.resolvedElementId)
        assertEquals("மேலும் விருப்பங்களைத் தட்டவும்", st1.instructionText)
        assertEquals("https://cdn.example/k1.mp3", st1.ttsAudioUrl)
        assertFalse(st1.completed)

        // Screen 2 matches k1 expectedAfterSignature -> locally advances to k2 and resolves e1
        val st2 = executor.onScreenUpdated(snap("s2", "com.whatsapp", "sig_menu", "e1", "Settings"), "en")!!
        assertEquals(2, st2.stepIndex)
        assertEquals("e1", st2.resolvedElementId)
        assertEquals("Tap Settings", st2.instructionText)
        assertEquals(listOf("k1"), reportedTaps)
        assertFalse(st2.completed)

        // Screen 3 matches k2 expectedAfterSignature -> completes locally without waiting on server
        val st3 = executor.onScreenUpdated(snap("s3", "com.whatsapp", "sig_settings", "e2", "Chats"), "en")!!
        assertTrue(st3.completed)
        assertTrue(executor.isCompleted)
        assertEquals(listOf("k1", "k2"), reportedTaps)
        assertEquals(3, reportedScreens.size)
        assertFalse(serverIntervened)

        // Deviation directive from server still hooks in cleanly
        executor.onServerStreamMessage(
            StreamMessageDto.StepDirective(
                seq = 9,
                directive = DirectiveDto.ProposeAction(
                    actionType = "OPEN_APP",
                    packageName = "com.whatsapp",
                    speechText = "Open WhatsApp",
                    captionText = "Open WhatsApp",
                ),
            ),
        )
        assertTrue(serverIntervened)
    }
}
