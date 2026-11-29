package ai.saarthi.overlay

import ai.saarthi.accessibility.EventDebouncer
import ai.saarthi.accessibility.SaarthiAccessibilityService
import ai.saarthi.device.DeviceApp
import ai.saarthi.device.DeviceContext
import ai.saarthi.device.DeviceContextProvider
import ai.saarthi.device.Evidence
import ai.saarthi.resolve.GuidanceStepNavigator
import ai.saarthi.screen.ScreenNormalizer
import android.graphics.RectF
import android.provider.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FastThemeAndPerceptionTest {

    @Test
    fun themeTokensMatchFlutterSaarthiColors() {
        assertEquals(0xFFFBF6F0.toInt(), SaarthiOverlayTheme.CREAM_BG)
        assertEquals(0xFFFDF7F0.toInt(), SaarthiOverlayTheme.CARD_WARM)
        assertEquals(0xFFF5E2D0.toInt(), SaarthiOverlayTheme.PEACH_SOFT)
        assertEquals(0xFFEBD2BC.toInt(), SaarthiOverlayTheme.PEACH_BORDER)
        assertEquals(0xFF8C4A1A.toInt(), SaarthiOverlayTheme.TERRACOTTA)
        assertEquals(0xFFD97736.toInt(), SaarthiOverlayTheme.AMBER_GLOW)
        assertEquals(0xFFFFB300.toInt(), SaarthiOverlayTheme.HIGHLIGHT_GOLD)
        assertEquals(0xFF2B1B10.toInt(), SaarthiOverlayTheme.INK_DARK)
        assertEquals(0xFF705847.toInt(), SaarthiOverlayTheme.INK_MUTED)
    }

    @Test
    fun eventDebouncerShouldProcessFastBypassesWindowTransitionsAtZeroMs() {
        val debouncer = EventDebouncer(windowDebounceMs = 35L, contentDebounceMs = 35L)

        // Own overlay events are always suppressed.
        assertFalse(debouncer.shouldProcessFast("ai.saarthi", "MainActivity", true, 1000L))

        // Initial foreground window processes immediately.
        assertTrue(debouncer.shouldProcessFast("com.whatsapp", "HomeActivity", true, 1000L))

        // First content update on the window sets the content baseline,
        // and rapid burst content within 35ms on the same window is debounced.
        assertTrue(debouncer.shouldProcessFast("com.whatsapp", "HomeActivity", false, 1005L))
        assertFalse(debouncer.shouldProcessFast("com.whatsapp", "HomeActivity", false, 1015L))

        // Window class change bypasses debounce at 0ms (within 1ms of suppressed content).
        assertTrue(debouncer.shouldProcessFast("com.whatsapp", "SettingsActivity", true, 1016L))

        // Package change also bypasses debounce at 0ms.
        assertTrue(debouncer.shouldProcessFast("com.android.settings", "SubSettings", true, 1017L))

        // Same window content update after 35ms passes cleanly.
        assertTrue(debouncer.shouldProcessFast("com.android.settings", "SubSettings", false, 1050L))
    }

    @Test
    fun localFastSnapshotPreservesResolutionAndSensitiveGuardWithoutSignature() {
        val normalNodes = listOf(
            ScreenNormalizer.RawNode(
                text = "More options",
                desc = null,
                viewId = "com.whatsapp:id/menuitem_overflow",
                role = "button",
                boundsNorm = listOf(0.85, 0.05, 0.98, 0.12),
                clickable = true,
                checked = null,
                visible = true,
            ),
            ScreenNormalizer.RawNode(
                text = "Call 9876543210",
                desc = null,
                viewId = null,
                role = "text",
                boundsNorm = listOf(0.1, 0.2, 0.8, 0.3),
                clickable = false,
                checked = null,
                visible = true,
            ),
        )

        val fastSnap = ScreenNormalizer.buildLocalFastSnapshot(
            "s_fast_1",
            "com.whatsapp",
            "HomeActivity",
            normalNodes,
        )
        assertNotNull(fastSnap)
        assertFalse(fastSnap!!.isSensitive)
        assertEquals(2, fastSnap.elements.size)
        // Local fast path skips SHA-256 signature calculation.
        assertEquals("", fastSnap.signature)
        assertEquals("More options", fastSnap.elements[0].text)

        // Sensitive screens (OTP / password) must still be flagged cleanly on fast path.
        val otpNodes = listOf(
            ScreenNormalizer.RawNode(
                text = "Enter your 6-digit OTP to verify",
                desc = null,
                viewId = null,
                role = "text",
                boundsNorm = listOf(0.1, 0.2, 0.9, 0.3),
                clickable = false,
                checked = null,
                visible = true,
            ),
        )
        val suppressedSnap = ScreenNormalizer.buildLocalFastSnapshot(
            "s_fast_otp",
            "com.example.bank",
            "OtpActivity",
            otpNodes,
        )
        assertNotNull(suppressedSnap)
        assertTrue(suppressedSnap!!.isSensitive)
        assertEquals("", suppressedSnap.signature)
    }

    @Test
    fun computeInitialStepIndexSkipsOpenStepImmediatelyWhenLaunchingTargetApp() {
        val multiStep = listOf(
            GuidanceStepNavigator.StepSpec(
                stepId = "open",
                caption = "Tap on WhatsApp",
                speechText = "Tap on WhatsApp",
                labels = listOf("WhatsApp"),
                expectedPackage = "com.whatsapp",
            ),
            GuidanceStepNavigator.StepSpec(
                stepId = "menu",
                caption = "Tap three dots",
                speechText = "Tap three dots",
                labels = listOf("More options"),
            ),
        )
        assertEquals(
            1,
            SaarthiAccessibilityService.computeInitialStepIndex(multiStep, "com.whatsapp", launchTargetOnStart = true),
        )
        assertEquals(
            0,
            SaarthiAccessibilityService.computeInitialStepIndex(multiStep, "com.whatsapp", launchTargetOnStart = false),
        )
        // Single-step open app plan stays on index 0
        assertEquals(
            0,
            SaarthiAccessibilityService.computeInitialStepIndex(multiStep.take(1), "com.whatsapp", launchTargetOnStart = true),
        )
    }

    @Test
    fun deviceContextFindsAnyInstalledAppInUtteranceAndResolvesSettingsActions() {
        val ctx = DeviceContext(
            apps = listOf(
                DeviceApp("WhatsApp", "com.whatsapp", launchable = true),
                DeviceApp("WhatsApp Business", "com.whatsapp.w4b", launchable = true),
                DeviceApp("Swiggy", "in.swiggy.android", launchable = true),
                DeviceApp("Instagram", "com.instagram.android", launchable = true),
            ),
            visiblePackages = emptySet(),
            evidenceSource = Evidence.PACKAGE_MANAGER,
            timestampMs = 1L,
        )

        assertEquals("in.swiggy.android", ctx.findAppInUtterance("Order biryani on Swiggy")?.packageName)
        assertEquals("com.instagram.android", ctx.findAppInUtterance("How to mute someone on Instagram")?.packageName)
        assertEquals("com.whatsapp.w4b", ctx.findAppInUtterance("Open WhatsApp Business settings")?.packageName)
        assertEquals(null, ctx.findAppInUtterance("Turn on Bluetooth")?.packageName)

        assertEquals(Settings.ACTION_BLUETOOTH_SETTINGS, DeviceContextProvider.resolveSettingsAction("Turn on Bluetooth"))
        assertEquals(Settings.ACTION_DISPLAY_SETTINGS, DeviceContextProvider.resolveSettingsAction("Enable dark mode"))
        assertEquals(Settings.ACTION_BATTERY_SAVER_SETTINGS, DeviceContextProvider.resolveSettingsAction("Check battery saver"))
    }

    @Test
    fun resolveTargetRectForDirectiveMapsElementIdsCleanly() {
        val bounds = listOf(
            RectF(0f, 0f, 100f, 50f),
            RectF(10f, 80f, 210f, 160f),
        )
        assertSame(bounds[1], SaarthiAccessibilityService.resolveTargetRectForDirective("e1", bounds))
        assertEquals(null, SaarthiAccessibilityService.resolveTargetRectForDirective("e9", bounds))
        assertEquals(null, SaarthiAccessibilityService.resolveTargetRectForDirective(null, bounds))
    }
}
