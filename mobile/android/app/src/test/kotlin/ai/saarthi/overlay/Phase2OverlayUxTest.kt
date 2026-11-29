package ai.saarthi.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase2OverlayUxTest {

    @Test
    fun assistantUiStateFlagsNeverContradict() {
        assertFalse(AssistantUiState.COLLAPSED.showsCard)
        assertFalse(AssistantUiState.COLLAPSED.showsWaveform)
        assertTrue(AssistantUiState.MINIMIZED.isMinimized)
        assertFalse(AssistantUiState.MINIMIZED.showsCard)

        assertTrue(AssistantUiState.LISTENING.showsCard)
        assertTrue(AssistantUiState.LISTENING.showsWaveform)
        assertTrue(AssistantUiState.THINKING.showsWaveform)
        assertTrue(AssistantUiState.SPEAKING.showsWaveform)

        assertTrue(AssistantUiState.GUIDING.showsCard)
        assertFalse(AssistantUiState.GUIDING.showsWaveform)
    }

    @Test
    fun assistantPlacementClampsSnapsAndAvoidsKeyboard() {
        val safe = CardPlacement.RectF(24f, 80f, 1056f, 2300f)

        val (cx, cy) = AssistantPlacement.clamp(-40, 2500, 180, 180, safe)
        assertEquals(24, cx)
        assertEquals(2120, cy)

        // Left, center, and right third snapping
        val margin = AssistantPlacement.snapMarginPx(3f)
        assertEquals(24 + margin, AssistantPlacement.snapX(80, 180, safe, 3f))
        assertEquals(24 + ((1032 - 180) / 2), AssistantPlacement.snapX(460, 180, safe, 3f))
        assertEquals(1056 - 180 - margin, AssistantPlacement.snapX(850, 180, safe, 3f))

        // Keyboard avoidance lifts only when overlapping
        assertNull(AssistantPlacement.avoidKeyboard(y = 600, h = 200, imeTopPx = 1400, gapPx = 24))
        assertEquals(1176, AssistantPlacement.avoidKeyboard(y = 1300, h = 200, imeTopPx = 1400, gapPx = 24))
    }

    @Test
    fun perceptualRmsMapsSilenceToZeroAndIncreasesWithAmplitude() {
        val silence = ShortArray(320) { 0 }
        assertEquals(0f, VoiceWaveformView.computePerceptualRms(silence), 0.0001f)

        val quiet = ShortArray(320) { 200 }
        val loud = ShortArray(320) { 12000 }
        val qRms = VoiceWaveformView.computePerceptualRms(quiet)
        val lRms = VoiceWaveformView.computePerceptualRms(loud)
        assertTrue(qRms > 0f)
        assertTrue(lRms > qRms && lRms <= 1f)
    }

    @Test
    fun sameTargetRectAbsorbsOnePixelJitter() {
        val a = CardPlacement.RectF(100f, 200f, 400f, 300f)
        val jitter = CardPlacement.RectF(101f, 199f, 401f, 300f)
        val moved = CardPlacement.RectF(120f, 200f, 420f, 300f)
        assertTrue(OverlayManager.isSameTargetRect(a, jitter))
        assertFalse(OverlayManager.isSameTargetRect(a, moved))
        assertFalse(OverlayManager.isSameTargetRect(null, a))
    }
}
