package ai.saarthi.screen

import android.accessibilityservice.AccessibilityService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VisionFallbackTest {

    @Test
    fun sparseness_secureError_and_numberedMarks() {
        val sparse = listOf(
            RedactedElement("e1", null, null, "id/a", "button", listOf(0.1f, 0.1f, 0.3f, 0.2f), "top_left", true, true),
            RedactedElement("e2", "Play", null, "id/b", "button", listOf(0.3f, 0.5f, 0.7f, 0.6f), "middle_center", true, true),
        )
        assertTrue(VisionFallbackHelper.isTreeSparse(sparse, minLabeledClickables = 3))

        val rich = (1..4).map { i ->
            RedactedElement("e$i", "Btn $i", null, "id/$i", "button", listOf(0.1f, 0.1f, 0.9f, 0.2f), "middle_center", true, true)
        }
        assertFalse(VisionFallbackHelper.isTreeSparse(rich, minLabeledClickables = 3))

        assertTrue(
            VisionFallbackHelper.isSecureScreenshotError(
                AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW,
            ),
        )
        assertFalse(VisionFallbackHelper.isSecureScreenshotError(0))

        val marks = VisionFallbackHelper.assignNumberedMarks(sparse)
        assertEquals(2, marks.size)
        assertEquals(1, marks[0].number)
        assertEquals("e1", marks[0].elementId)
        assertEquals(2, marks[1].number)
        assertEquals("e2", marks[1].elementId)
    }

    @Test
    fun preUploadBlur_pixelates_content_region_and_downscales() {
        val (w, h) = VisionFallbackHelper.computeDownscaledDimensions(2048, 1024, maxDimPx = 1024)
        assertEquals(1024, w)
        assertEquals(512, h)

        val imgW = 16
        val imgH = 16
        val pixels = IntArray(imgW * imgH) { idx -> idx }
        // Pixelate [0, 0, 8, 8) with blockSize=4
        VisionFallbackHelper.pixelateRegion(pixels, imgW, imgH, 0, 0, 8, 8, blockSize = 4)

        // All pixels inside top-left 4x4 block equal pixel (0,0) == 0
        for (y in 0 until 4) {
            for (x in 0 until 4) {
                assertEquals(0, pixels[y * imgW + x])
            }
        }
        // Outside blurred region (12, 12) remains untouched
        assertEquals(12 * imgW + 12, pixels[12 * imgW + 12])
    }
}
