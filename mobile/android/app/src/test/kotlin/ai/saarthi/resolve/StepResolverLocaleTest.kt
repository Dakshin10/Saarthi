package ai.saarthi.resolve

import ai.saarthi.net.model.TargetSpecDto
import ai.saarthi.screen.RedactedElement
import ai.saarthi.screen.RedactedSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StepResolverLocaleTest {

    private fun element(id: String, text: String, region: String = "middle_center") = RedactedElement(
        id = id,
        text = text,
        contentDesc = null,
        viewId = null,
        role = "list_item",
        boundsNorm = listOf(0.05f, 0.2f, 0.95f, 0.3f),
        region = region,
        clickable = true,
        visible = true,
    )

    private fun snap(vararg els: RedactedElement) = RedactedSnapshot(
        snapshotId = "s1",
        packageName = "com.android.settings",
        windowClass = "Settings",
        elements = els.toList(),
        truncated = false,
        imeVisible = false,
        uiLocaleGuess = "en",
        signature = "sig1",
    )

    @Test
    fun `normalizes NFKC fullwidth diacritics and zero-width chars`() {
        assertEquals("wifi", StepResolver.normalizeForLocaleMatch("Ｗｉ\u200BＦｉ"))
        assertEquals("cafe settings", StepResolver.normalizeForLocaleMatch("  Café   Settings "))
        // Preserves Tamil & Devanagari vowel signs while stripping zero-width joiners
        assertEquals("திரை", StepResolver.normalizeForLocaleMatch("தி\u200Bரை"))
        assertEquals("डिस्प्ले", StepResolver.normalizeForLocaleMatch("डि\u200Cस्प्ले"))
    }

    @Test
    fun `resolves localized Tamil and Hindi labels`() {
        val taRes = StepResolver.resolve(
            TargetSpecDto(labels = listOf("திரை", "Display"), packageName = "com.android.settings"),
            snap(element("e0", "திரை\u200B"), element("e1", "ஒலி")),
        )
        assertEquals(StepResolver.Status.RESOLVED, taRes.status)
        assertEquals("e0", taRes.elementId)

        val hiRes = StepResolver.resolve(
            TargetSpecDto(labels = listOf("डिस्प्ले"), packageName = "com.android.settings"),
            snap(element("e0", "बैटरी"), element("e1", "डिस्प्ले")),
        )
        assertEquals(StepResolver.Status.RESOLVED, hiRes.status)
        assertEquals("e1", hiRes.elementId)
    }

    @Test
    fun `fuzzy Levenshtein tolerates small OEM spelling drift without false matching short words`() {
        val sim = StepResolver.normalizedEditSimilarity("font size and style", "font size and styl")
        assertTrue("Expected high similarity, got $sim", sim >= 0.90f)

        val res = StepResolver.resolve(
            TargetSpecDto(
                labels = listOf("Display brightness"),
                roles = listOf("list_item"),
                packageName = "com.android.settings",
            ),
            snap(element("e0", "Display brigtness"), element("e1", "Sound")),
        )
        assertEquals(StepResolver.Status.RESOLVED, res.status)
        assertEquals("e0", res.elementId)

        val unrelated = StepResolver.resolve(
            TargetSpecDto(labels = listOf("Call"), packageName = "com.android.settings"),
            snap(element("e0", "Wall")),
        )
        assertEquals(StepResolver.Status.NOT_FOUND, unrelated.status)
    }
}
