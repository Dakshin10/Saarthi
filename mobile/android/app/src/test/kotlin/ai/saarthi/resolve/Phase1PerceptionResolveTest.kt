package ai.saarthi.resolve

import ai.saarthi.accessibility.SaarthiAccessibilityService
import ai.saarthi.net.model.TargetSpecDto
import ai.saarthi.screen.RedactedElement
import ai.saarthi.screen.RedactedSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class Phase1PerceptionResolveTest {

    private fun snap(vararg elements: RedactedElement) = RedactedSnapshot(
        snapshotId = "s_p1",
        packageName = "com.example.app",
        windowClass = null,
        elements = elements.toList(),
        truncated = false,
        imeVisible = false,
        uiLocaleGuess = "en",
        signature = "sig_p1",
    )

    @Test
    fun accessibilityScanCapIsRaisedTo600AndHintTextFallbackWorks() {
        assertEquals(600, SaarthiAccessibilityService.MAX_SCAN_NODES)
        assertEquals("Search", SaarthiAccessibilityService.resolveDisplayText("Search", "Where to?"))
        assertEquals("Where to?", SaarthiAccessibilityService.resolveDisplayText("   ", "Where to?"))
        assertEquals("Where to?", SaarthiAccessibilityService.resolveDisplayText(null, " Where to? "))
        assertNull(SaarthiAccessibilityService.resolveDisplayText(null, "  "))
    }

    @Test
    fun wordBoundaryRejectsSubstringFalsePositivesLikeCallInRecall() {
        val snapshot = snap(
            RedactedElement(
                id = "e0",
                text = "Recall Settings",
                contentDesc = null,
                viewId = "com.example:id/recall_btn",
                role = "button",
                boundsNorm = listOf(0.1f, 0.2f, 0.9f, 0.3f),
                region = "top_center",
                clickable = true,
                visible = true,
            ),
            RedactedElement(
                id = "e1",
                text = "Video Call",
                contentDesc = null,
                viewId = "com.example:id/call_btn",
                role = "button",
                boundsNorm = listOf(0.1f, 0.4f, 0.9f, 0.5f),
                region = "middle_center",
                clickable = true,
                visible = true,
            ),
        )

        // "call" must match "Video Call" (whole word), never "Recall Settings"
        val res = StepResolver.resolve(TargetSpecDto(labels = listOf("call"), roles = listOf("button")), snapshot)
        assertEquals(StepResolver.Status.RESOLVED, res.status)
        assertEquals("e1", res.elementId)

        // When only "Recall Settings" exists, "call" must NOT resolve
        val recallOnly = snap(snapshot.elements[0])
        val miss = StepResolver.resolve(TargetSpecDto(labels = listOf("call"), roles = listOf("button")), recallOnly)
        assertEquals(StepResolver.Status.NOT_FOUND, miss.status)
    }

    @Test
    fun separatorStrippedNormalizedMatchesWifiVariants() {
        val snapshot = snap(
            RedactedElement(
                id = "e0",
                text = "Wi-Fi",
                contentDesc = null,
                viewId = "com.android.settings:id/wifi_row",
                role = "text",
                boundsNorm = listOf(0.05f, 0.2f, 0.95f, 0.28f),
                region = "top_center",
                clickable = true,
                visible = true,
            ),
        )
        val res = StepResolver.resolve(TargetSpecDto(labels = listOf("wifi"), roles = listOf("text")), snapshot)
        assertEquals(StepResolver.Status.RESOLVED, res.status)
        assertEquals("e0", res.elementId)
    }

    @Test
    fun overlappingLabelInsideClickableButtonCollapsesInsteadOfAmbiguous() {
        val snapshot = snap(
            RedactedElement(
                id = "e0",
                text = "Book now",
                contentDesc = null,
                viewId = null,
                role = "button",
                boundsNorm = listOf(0.1f, 0.7f, 0.9f, 0.8f),
                region = "bottom_center",
                clickable = true,
                visible = true,
            ),
            RedactedElement(
                id = "e1",
                text = "Book now",
                contentDesc = null,
                viewId = null,
                role = "text",
                boundsNorm = listOf(0.3f, 0.72f, 0.7f, 0.78f),
                region = "bottom_center",
                clickable = false,
                visible = true,
            ),
        )
        val res = StepResolver.resolve(TargetSpecDto(labels = listOf("Book now")), snapshot)
        assertEquals(StepResolver.Status.RESOLVED, res.status)
        assertEquals("e0", res.elementId)
    }

    @Test
    fun rejectsNonInteractiveContainerWithMatchingViewIdAndResolvesBackAndDismissTargets() {
        val containerOnly = snap(
            RedactedElement(
                id = "e0",
                text = null,
                contentDesc = null,
                viewId = "com.example:id/search_container",
                role = "other",
                boundsNorm = listOf(0f, 0f, 1f, 1f),
                region = "middle_center",
                clickable = false,
                visible = true,
            ),
        )
        val res = StepResolver.resolve(
            TargetSpecDto(labels = listOf("Search"), viewIdHints = listOf("search")),
            containerOnly,
        )
        assertEquals(StepResolver.Status.NOT_FOUND, res.status)

        val wrongScreenSnap = snap(
            RedactedElement(
                id = "e0",
                text = null,
                contentDesc = "Navigate up",
                viewId = "com.example:id/toolbar_back",
                role = "image_button",
                boundsNorm = listOf(0.02f, 0.04f, 0.14f, 0.10f),
                region = "top_left",
                clickable = true,
                visible = true,
            ),
            RedactedElement(
                id = "e1",
                text = "Not now",
                contentDesc = null,
                viewId = "com.example:id/btn_not_now",
                role = "button",
                boundsNorm = listOf(0.1f, 0.7f, 0.45f, 0.78f),
                region = "bottom_left",
                clickable = true,
                visible = true,
            ),
        )
        assertEquals("e0", StepResolver.resolveBackTarget(wrongScreenSnap))
        val dismiss = StepResolver.resolveDialogDismissTarget(wrongScreenSnap)
        assertEquals("e1", dismiss?.first)
        assertEquals("Not now", dismiss?.second)
    }
}
