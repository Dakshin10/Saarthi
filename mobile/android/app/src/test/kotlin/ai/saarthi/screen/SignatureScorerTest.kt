package ai.saarthi.screen

import ai.saarthi.net.model.NodeMatcherDto
import ai.saarthi.net.model.ScreenSpecDto
import ai.saarthi.net.model.WindowKind
import ai.saarthi.replay.Fx
import ai.saarthi.screen.SignatureScorer.Band
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SignatureScorerTest {

    private val wa = "com.whatsapp"
    private val settingsSpec = ScreenSpecDto(
        packageName = wa,
        windowKind = WindowKind.APPLICATION,
        titleAny = listOf("Settings", "அமைப்புகள்", "सेटिंग्स"),
        mustHave = listOf(NodeMatcherDto(resourceId = "com.whatsapp:id/profile_info")),
        fingerprint = listOf("com.whatsapp:id/profile_info|LinearLayout", "android:id/title|LinearLayout"),
    )

    private fun settingsScreen(titleText: String = "Settings", vararg extra: SnapNode) = Fx.screen(
        wa,
        Fx.title(titleText),
        Fx.node("p", text = "Ravi", rid = "com.whatsapp:id/profile_info", cls = "android.widget.LinearLayout", clickable = true),
        Fx.row("r1", "Account"),
        Fx.row("r2", "Chats", y = 0.4f),
        *extra,
    )

    @Test
    fun `exact screen scores MATCH with breakdown`() {
        val r = SignatureScorer.score(settingsSpec, settingsScreen())
        assertEquals(Band.MATCH, r.band)
        assertEquals(1f, r.breakdown.getValue("title"), 0.001f)
        assertEquals(1f, r.breakdown.getValue("must_have"), 0.001f)
        assertTrue(r.informative)
    }

    @Test
    fun `package mismatch is a hard zero`() {
        val r = SignatureScorer.score(settingsSpec, Fx.screen("com.android.settings", Fx.title("Settings")))
        assertEquals(0f, r.score, 0f)
        assertEquals(Band.MISMATCH, r.band)
    }

    @Test
    fun `dynamic chat list content still MATCHes the chats screen`() {
        val chatsSpec = ScreenSpecDto(
            packageName = wa,
            windowKind = WindowKind.APPLICATION,
            mustHave = listOf(NodeMatcherDto(resourceId = "com.whatsapp:id/menuitem_overflow")),
            fingerprint = listOf("com.whatsapp:id/menuitem_overflow|ImageView", "com.whatsapp:id/contact_row_container|RelativeLayout"),
        )
        fun chats(vararg names: String) = Fx.screen(
            wa,
            Fx.node("o", desc = "More options", rid = "com.whatsapp:id/menuitem_overflow", cls = "android.widget.ImageView", clickable = true),
            *names.mapIndexed { i, n ->
                Fx.node("c$i", text = "$n · ${10 + i}:0$i", rid = "com.whatsapp:id/contact_row_container",
                    cls = "android.widget.RelativeLayout", clickable = true, b = listOf(0f, 0.2f + i * 0.08f, 1f, 0.27f + i * 0.08f))
            }.toTypedArray(),
        )
        val before = SignatureScorer.score(chatsSpec, chats("Amma", "Ravi"))
        val after = SignatureScorer.score(chatsSpec, chats("New message", "Amma", "Ravi", "Office group", "Ad: Offer"))
        assertEquals(Band.MATCH, before.band)
        assertEquals(Band.MATCH, after.band)
        assertEquals(before.score, after.score, 0.001f)
    }

    @Test
    fun `title-less screen is scored on its other components only`() {
        val spec = ScreenSpecDto(packageName = wa, mustHave = listOf(NodeMatcherDto(textAny = listOf("Font size"))))
        val r = SignatureScorer.score(spec, Fx.screen(wa, Fx.row("f", "Font size")))
        assertEquals(Band.MATCH, r.band)
        assertFalse(r.breakdown.containsKey("title"))
    }

    @Test
    fun `same title on two different screens is separated by anchors`() {
        val chatsSettings = ScreenSpecDto(
            packageName = wa,
            titleAny = listOf("Settings"),
            mustHave = listOf(NodeMatcherDto(textAny = listOf("Font size")), NodeMatcherDto(textAny = listOf("Theme"))),
        )
        val topSettings = settingsScreen()
        val chatSettingsScreen = Fx.screen(wa, Fx.title("Settings"), Fx.row("f", "Font size"), Fx.row("t", "Theme", y = 0.4f))
        assertEquals(Band.MATCH, SignatureScorer.score(chatsSettings, chatSettingsScreen).band)
        assertTrue(SignatureScorer.score(chatsSettings, topSettings).band != Band.MATCH)
    }

    @Test
    fun `tamil and hindi system language titles match multilingual spec`() {
        assertEquals(Band.MATCH, SignatureScorer.score(settingsSpec, settingsScreen("அமைப்புகள்")).band)
        assertEquals(Band.MATCH, SignatureScorer.score(settingsSpec, settingsScreen("सेटिंग्स")).band)
    }

    @Test
    fun `must_not_have applies a penalty`() {
        val spec = settingsSpec.copy(mustNotHave = listOf(NodeMatcherDto(textAny = listOf("Archived"))))
        val clean = SignatureScorer.score(spec, settingsScreen())
        val dirty = SignatureScorer.score(spec, settingsScreen("Settings", Fx.row("a", "Archived", y = 0.6f)))
        assertTrue(dirty.score < clean.score)
        assertTrue(dirty.breakdown.getValue("must_not_have") > 0f)
    }

    @Test
    fun `package-only spec is uninformative`() {
        val r = SignatureScorer.score(ScreenSpecDto(packageName = wa), settingsScreen())
        assertFalse(r.informative)
    }

    @Test
    fun `window kind component distinguishes popup from app screen`() {
        val popupSpec = ScreenSpecDto(packageName = wa, windowKind = WindowKind.POPUP_MENU, mustHave = listOf(NodeMatcherDto(textAny = listOf("Settings"))))
        val popup = Fx.screen(wa, Fx.row("s", "Settings"), top = WindowKind.POPUP_MENU)
        val plain = Fx.screen(wa, Fx.row("s", "Settings"))
        assertEquals(Band.MATCH, SignatureScorer.score(popupSpec, popup).band)
        assertTrue(SignatureScorer.score(popupSpec, plain).score < SignatureScorer.score(popupSpec, popup).score)
    }
}
