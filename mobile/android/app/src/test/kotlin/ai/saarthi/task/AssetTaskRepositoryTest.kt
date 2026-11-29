package ai.saarthi.task

import ai.saarthi.accessibility.SaarthiAccessibilityService.GuidedStepSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AssetTaskRepositoryTest {

    @Test
    fun matches_english_and_tamil_utterances_without_backend() {
        val whatsapp = AssetTaskRepository.OfflineRecipe(
            recipeId = "whatsapp.font_size.v2",
            version = "2.0",
            appPackage = "com.whatsapp",
            intentKeywords = listOf("font size", "text size", "எழுத்து அளவு"),
            steps = listOf(
                GuidedStepSpec("s1", "Open WhatsApp", "Open WhatsApp", listOf("WhatsApp"), emptyList(), listOf("link_or_row"), null, "com.whatsapp")
            ),
        )
        val settings = AssetTaskRepository.OfflineRecipe(
            recipeId = "settings.display_font_size.v1",
            version = "1.0",
            appPackage = "com.android.settings",
            intentKeywords = listOf("phone text size", "display size"),
            steps = listOf(
                GuidedStepSpec("d1", "Open Settings", "Open Settings", listOf("Settings"), emptyList(), listOf("link_or_row"), null, "com.android.settings")
            ),
        )
        val repo = AssetTaskRepository.of(listOf(whatsapp, settings))

        val enMatch = repo.matchByUtterance("please increase font size")
        assertNotNull(enMatch)
        assertEquals("whatsapp.font_size.v2", enMatch!!.recipeId)

        val taMatch = repo.matchByUtterance("எழுத்து அளவு பெரிதாக்கு")
        assertNotNull(taMatch)
        assertEquals("whatsapp.font_size.v2", taMatch!!.recipeId)

        assertNull(repo.matchByUtterance("book a flight to delhi"))
    }
}
