package ai.saarthi.voice

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class Phase5ScriptVerificationTest {

    @Test
    fun presenceNotMajorityHandlesCodeSwitchAndRomanizedTanglish() {
        // Code-switched Devanagari + Latin keeps hi-IN even when Latin has more letters
        assertEquals("hi-IN", IndianLanguageScript.reconcile("amount यहाँ भरिए", "hi"))

        // Code-switched Tamil + Latin keeps ta-IN
        assertEquals("ta-IN", IndianLanguageScript.reconcile("WhatsApp திறக்கவும்", "ta_mixed"))

        // Pure romanized Tanglish claimed as ta-IN falls back safely to en-IN for TTS
        assertEquals("en-IN", IndianLanguageScript.reconcile("settings open pannunga", "ta-IN"))

        // Mislabelled Devanagari claimed as en-IN corrects to hi-IN
        assertEquals("hi-IN", IndianLanguageScript.reconcile("आगे बढ़ें", "en-IN"))

        // safeTtsLocale maps cleanly to Locale
        assertEquals(Locale("en", "IN"), IndianLanguageScript.safeTtsLocale("open settings", Locale("ta", "IN")))
        assertEquals(Locale("ta", "IN"), IndianLanguageScript.safeTtsLocale("அமைப்புகளைத் திற", Locale("ta", "IN")))
    }

    @Test
    fun nativeNamesCoverSupportedIndianLanguages() {
        assertEquals("தமிழ்", IndianLanguageScript.nativeName("ta"))
        assertEquals("हिन्दी", IndianLanguageScript.nativeName("hi"))
        assertEquals("తెలుగు", IndianLanguageScript.nativeName("te"))
        assertEquals("English", IndianLanguageScript.nativeName("unknown"))
    }
}
