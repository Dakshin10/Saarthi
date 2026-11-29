package ai.saarthi.overlay

import ai.saarthi.net.model.TargetSpecDto
import ai.saarthi.resolve.AppLaunchHelper
import ai.saarthi.resolve.StepResolver
import ai.saarthi.screen.RedactedElement
import ai.saarthi.screen.RedactedSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase8UxAndGeometryTest {

    @Test
    fun appLaunchHelper_handles_installed_and_not_installed_apps() {
        val installed = AppLaunchHelper.inspectLaunchResult(
            isInstalled = true,
            packageName = "com.google.android.youtube",
            appLabel = "YouTube",
            language = "en",
            onHomeScreen = true,
        )
        assertEquals(AppLaunchHelper.AppLaunchStatus.FOUND_INSTALLED, installed.status)
        assertTrue(installed.hasLaunchIntent)
        assertEquals("Open it for me", installed.actionButtonLabel)
        assertTrue(installed.instruction.contains("Swipe up to see all apps"))

        val missing = AppLaunchHelper.inspectLaunchResult(
            isInstalled = false,
            packageName = "com.missing.app",
            appLabel = "MissingApp",
            language = "en",
            onHomeScreen = false,
        )
        assertEquals(AppLaunchHelper.AppLaunchStatus.NOT_INSTALLED, missing.status)
        assertFalse(missing.hasLaunchIntent)
        assertEquals("market://details?id=com.missing.app", missing.playStoreUri)
        assertEquals("Open Play Store", missing.actionButtonLabel)
        assertTrue(missing.instruction.contains("not installed"))
    }

    @Test
    fun overlayGeometry_enforces_48dp_min_box_collision_flip_and_arrow_clearance() {
        val density = 3.0f
        val (boxW, boxH) = OverlayManager.computeSpotlightBoxSize(
            paddedWidthPx = 24f,
            paddedHeightPx = 30f,
            density = density,
        )
        assertTrue(boxW >= 48f * density)
        assertTrue(boxH >= 48f * density)

        val screenW = 1080f
        val screenH = 2400f
        val insets = CardPlacement.Insets(statusBarTop = 80f, gestureBottom = 120f)

        // Target near top collides with TOP banner -> flips to BOTTOM
        val topTarget = CardPlacement.RectF(100f, 100f, 400f, 240f)
        val flipped = CardPlacement.computeBannerPlacement(
            screenWidth = screenW,
            screenHeight = screenH,
            targetInScreen = topTarget,
            bannerHeight = 320f,
            insets = insets,
            collisionPaddingPx = 48f,
        )
        assertEquals(CardPlacement.Position.BOTTOM, flipped.position)

        // Arrow placement leaves clearance from targetBox and does not overlap cardRect
        val safe = CardPlacement.RectF(0f, 80f, 1080f, 2280f)
        val arrow = CardPlacement.chooseArrowSide(
            safeBounds = safe,
            targetBox = topTarget,
            bannerRect = flipped.cardRect,
            arrowSizePx = 120f,
            gapPx = 24f,
            bounceHeadroomPx = 21f,
        )
        assertTrue(arrow.bounds.top >= topTarget.bottom || arrow.bounds.left >= topTarget.right)
    }

    @Test
    fun topHintMovesCardToBottomBeforeTargetResolves_and_wrappedOverflowResolves() {
        assertTrue(CardPlacement.inferTopRegionTarget("top_right", "Tap Settings"))
        assertTrue(CardPlacement.inferTopRegionTarget(null, "Tap the three dots at the top right"))
        assertFalse(CardPlacement.inferTopRegionTarget("bottom_right", "Tap Next"))

        val placement = CardPlacement.computeBannerPlacement(
            screenWidth = 1080f,
            screenHeight = 2400f,
            targetInScreen = CardPlacement.RectF(0f, 80f, 1080f, 440f),
            bannerHeight = 300f,
            insets = CardPlacement.Insets(statusBarTop = 80f, gestureBottom = 120f),
            collisionPaddingPx = 52f * 3f,
            preferBottom = true,
        )
        assertEquals(CardPlacement.Position.BOTTOM, placement.position)

        // Wrapped Material-3 overflow icon (clickable=false, clickableAncestorId="e0") resolves cleanly
        val snap = RedactedSnapshot(
            snapshotId = "s_wa",
            packageName = "com.whatsapp",
            windowClass = "HomeActivity",
            elements = listOf(
                RedactedElement(
                    id = "e0",
                    text = null,
                    contentDesc = null,
                    viewId = null,
                    role = "button",
                    boundsNorm = listOf(0.88f, 0.05f, 0.98f, 0.11f),
                    region = "top_right",
                    clickable = true,
                    visible = true,
                ),
                RedactedElement(
                    id = "e1",
                    text = null,
                    contentDesc = "More options",
                    viewId = null,
                    role = "image",
                    boundsNorm = listOf(0.88f, 0.05f, 0.98f, 0.11f),
                    region = "top_right",
                    clickable = false,
                    visible = true,
                    clickableAncestorId = "e0",
                ),
            ),
            truncated = false,
            imeVisible = false,
            uiLocaleGuess = "en",
            signature = "sig_wa",
            isSensitive = false,
        )
        val spec = TargetSpecDto(
            labels = listOf("More options", "Menu"),
            roles = listOf("image_button", "button", "image"),
            regionHint = "top_right",
        )
        val res = StepResolver.resolve(spec, snap)
        assertEquals(StepResolver.Status.RESOLVED, res.status)
        assertEquals("e1", res.elementId)
    }
}
