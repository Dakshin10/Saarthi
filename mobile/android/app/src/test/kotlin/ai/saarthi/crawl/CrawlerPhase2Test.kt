package ai.saarthi.crawl

import ai.saarthi.net.model.NavAppDto
import ai.saarthi.screen.RedactedElement
import ai.saarthi.screen.ScreenSignature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CrawlerPhase2Test {

    @Test
    fun screenSignature_ignores_timestamps_unread_counts_chat_previews_and_battery() {
        val snapA = listOf(
            RedactedElement("e0", "Chats", null, "com.whatsapp:id/tab_chats", "text", listOf(0.1f, 0.1f, 0.3f, 0.15f), "top_left", true, true),
            RedactedElement("e1", null, "More options", "com.whatsapp:id/menuitem_overflow", "image_button", listOf(0.9f, 0.04f, 0.99f, 0.1f), "top_right", true, true),
            RedactedElement("e2", "10:42 AM", null, "com.whatsapp:id/conversations_row_date", "text", listOf(0.8f, 0.2f, 0.95f, 0.25f), "top_right", false, true),
            RedactedElement("e3", "Hey see you at 5pm", null, "com.whatsapp:id/single_msg_tv", "text", listOf(0.2f, 0.25f, 0.8f, 0.3f), "middle_center", false, true),
            RedactedElement("e4", "3 unread messages", null, null, "text", listOf(0.8f, 0.25f, 0.95f, 0.3f), "middle_right", false, true),
            RedactedElement("e5", "Battery 87%", null, "com.android.systemui:id/battery_percent", "text", listOf(0.8f, 0.0f, 0.95f, 0.03f), "top_right", false, true),
            RedactedElement("e6", "Settings", null, "com.whatsapp:id/settings", "text", listOf(0.1f, 0.5f, 0.5f, 0.6f), "middle_left", true, true),
        )
        val snapB = listOf(
            RedactedElement("e0", "Chats", null, "com.whatsapp:id/tab_chats", "text", listOf(0.1f, 0.1f, 0.3f, 0.15f), "top_left", true, true),
            RedactedElement("e1", null, "More options", "com.whatsapp:id/menuitem_overflow", "image_button", listOf(0.9f, 0.04f, 0.99f, 0.1f), "top_right", true, true),
            RedactedElement("e2", "11:58 PM", null, "com.whatsapp:id/conversations_row_date", "text", listOf(0.8f, 0.2f, 0.95f, 0.25f), "top_right", false, true),
            RedactedElement("e3", "Running late, call me", null, "com.whatsapp:id/single_msg_tv", "text", listOf(0.2f, 0.25f, 0.8f, 0.3f), "middle_center", false, true),
            RedactedElement("e4", "42 unread messages", null, null, "text", listOf(0.8f, 0.25f, 0.95f, 0.3f), "middle_right", false, true),
            RedactedElement("e5", "Battery 19%", null, "com.android.systemui:id/battery_percent", "text", listOf(0.8f, 0.0f, 0.95f, 0.03f), "top_right", false, true),
            RedactedElement("e6", "Settings", null, "com.whatsapp:id/settings", "text", listOf(0.1f, 0.5f, 0.5f, 0.6f), "middle_left", true, true),
        )

        val sigA = ScreenSignature.compute("com.whatsapp", "com.whatsapp.HomeActivity", snapA)
        val sigB = ScreenSignature.compute("com.whatsapp", "com.whatsapp.HomeActivity", snapB)
        assertEquals(sigA, sigB)
    }

    @Test
    fun crawlBlocklist_enforces_multilingual_terms_and_terminal_widgets_without_false_positives() {
        val blockedSamples = listOf(
            "Send",
            "Voice call",
            "Video call",
            "Pay now",
            "Request money",
            "Delete chat",
            "Clear all data",
            "Block contact",
            "Report issue",
            "Log out",
            "Sign out",
            "Delete account",
            "Change number",
            "Uninstall",
            "Reset options",
            "Factory reset",
            "Buy storage",
            "Subscribe",
            "Post update",
            "Share link",
            "Forward",
            "Invite friends",
            // Tamil
            "பணம் செலுத்து",
            "நீக்கு",
            "வெளியேறு",
            "மீட்டமை",
            "நிறுவல் நீக்கு",
            // Hindi
            "भुगतान करें",
            "खाता हटाएँ",
            "फ़ैक्टरी रीसेट",
            "अनइंस्टॉल",
            "भेजें",
        )
        for (sample in blockedSamples) {
            assertEquals(
                "Expected BLOCKLISTED_ACTION for '$sample'",
                CrawlBlocklist.SkipReason.BLOCKLISTED_ACTION,
                CrawlBlocklist.classifyNode("android.widget.Button", sample),
            )
        }

        for (widget in listOf(
            "android.widget.Switch",
            "androidx.appcompat.widget.SwitchCompat",
            "com.google.android.material.materialswitch.MaterialSwitch",
            "android.widget.CheckBox",
            "android.widget.RadioButton",
            "android.widget.SeekBar",
            "android.widget.EditText",
        )) {
            assertEquals(
                CrawlBlocklist.SkipReason.TERMINAL_CONTROL,
                CrawlBlocklist.classifyNode(widget, "Enable"),
            )
        }

        // Safe navigation labels (note "Display" contains substring "pay" visually in speech/spelling only as s-p-l-a-y, must stay SAFE)
        for (safe in listOf("Display", "Display size and text", "Chats", "Font size", "Notifications", "Wallpaper")) {
            assertEquals(
                "Expected SAFE for '$safe'",
                CrawlBlocklist.SkipReason.SAFE,
                CrawlBlocklist.classifyNode("android.widget.LinearLayout", safe),
            )
        }
    }

    @Test
    fun crawlerTreeTools_collapses_chat_lists_preserves_settings_and_cuts_off_sensitive_screens() {
        val app = NavAppDto("com.whatsapp", "WhatsApp", "2.24.*", "aosp", "en")

        // 1. Repeated chat list rows -> explore only row 0, structurally, without storing contact/preview text
        fun chatRow(idx: Int, name: String, preview: String, time: String) = CrawlerTreeTools.RawTreeNode(
            id = "row_$idx",
            viewId = "com.whatsapp:id/contact_row_container",
            className = "android.widget.RelativeLayout",
            text = null,
            contentDesc = null,
            bounds = CrawlerTreeTools.RawBounds(0, 200 + idx * 180, 1080, 360 + idx * 180),
            clickable = true,
            checked = null,
            visible = true,
            isPassword = false,
            scrollable = false,
            indexInParent = idx,
            parentClassName = "androidx.recyclerview.widget.RecyclerView",
            parentViewId = "com.whatsapp:id/conversations_list",
            childClassSignature = "ImageView,TextView,TextView,TextView",
            children = listOf(
                CrawlerTreeTools.RawTreeNode("c_${idx}_1", "com.whatsapp:id/conversations_row_contact_name", "android.widget.TextView", name, null, CrawlerTreeTools.RawBounds(150, 210 + idx * 180, 600, 260 + idx * 180), false, null, true, false, false, 0, "RelativeLayout", "com.whatsapp:id/contact_row_container", ""),
                CrawlerTreeTools.RawTreeNode("c_${idx}_2", "com.whatsapp:id/single_msg_tv", "android.widget.TextView", preview, null, CrawlerTreeTools.RawBounds(150, 270 + idx * 180, 800, 320 + idx * 180), false, null, true, false, false, 1, "RelativeLayout", "com.whatsapp:id/contact_row_container", ""),
                CrawlerTreeTools.RawTreeNode("c_${idx}_3", "com.whatsapp:id/conversations_row_date", "android.widget.TextView", time, null, CrawlerTreeTools.RawBounds(850, 210 + idx * 180, 1050, 250 + idx * 180), false, null, true, false, false, 2, "RelativeLayout", "com.whatsapp:id/contact_row_container", ""),
            ),
        )

        val chatsRoot = CrawlerTreeTools.RawTreeNode(
            id = "root",
            viewId = null,
            className = "android.widget.FrameLayout",
            text = null,
            contentDesc = null,
            bounds = CrawlerTreeTools.RawBounds(0, 0, 1080, 2400),
            clickable = false,
            checked = null,
            visible = true,
            isPassword = false,
            scrollable = false,
            indexInParent = 0,
            parentClassName = null,
            parentViewId = null,
            childClassSignature = "ImageButton,RecyclerView",
            children = listOf(
                CrawlerTreeTools.RawTreeNode("overflow", "com.whatsapp:id/menuitem_overflow", "android.widget.ImageButton", null, "More options", CrawlerTreeTools.RawBounds(950, 80, 1060, 180), true, null, true, false, false, 0, "FrameLayout", null, ""),
                CrawlerTreeTools.RawTreeNode(
                    id = "list",
                    viewId = "com.whatsapp:id/conversations_list",
                    className = "androidx.recyclerview.widget.RecyclerView",
                    text = null,
                    contentDesc = null,
                    bounds = CrawlerTreeTools.RawBounds(0, 200, 1080, 2200),
                    clickable = false,
                    checked = null,
                    visible = true,
                    isPassword = false,
                    scrollable = true,
                    indexInParent = 1,
                    parentClassName = "FrameLayout",
                    parentViewId = null,
                    childClassSignature = "RelativeLayout,RelativeLayout,RelativeLayout",
                    children = listOf(
                        chatRow(0, "Anitha Sharma", "Hey see you at 5pm", "10:42 AM"),
                        chatRow(1, "Ramesh Kumar", "Call me back", "09:15 AM"),
                        chatRow(2, "Karthik", "Sent the PDF", "Yesterday"),
                    ),
                ),
            ),
        )

        val analyzed = CrawlerTreeTools.analyzeScreen("s1", app, "HomeActivity", chatsRoot, 1080f, 2400f)!!
        assertEquals(2, analyzed.collapsedListRowsCount)
        assertEquals(2, analyzed.clickCandidates.size) // overflow + ONLY first chat row
        val structuralRow = analyzed.clickCandidates.first { it.selector.structuralOnly }
        assertEquals(0, structuralRow.selector.indexAmongSiblings)
        assertEquals(null, structuralRow.selector.text.en)
        assertFalse(analyzed.screenDto.toJson().toString().contains("Anitha"))
        assertFalse(analyzed.screenDto.toJson().toString().contains("Ramesh"))

        // 2. Settings screen with terminal Switch -> switch recorded as terminal, never clickable
        val settingsRoot = CrawlerTreeTools.RawTreeNode(
            id = "sroot",
            viewId = null,
            className = "android.widget.FrameLayout",
            text = null,
            contentDesc = null,
            bounds = CrawlerTreeTools.RawBounds(0, 0, 1080, 2400),
            clickable = false,
            checked = null,
            visible = true,
            isPassword = false,
            scrollable = false,
            indexInParent = 0,
            parentClassName = null,
            parentViewId = null,
            childClassSignature = "RecyclerView",
            children = listOf(
                CrawlerTreeTools.RawTreeNode(
                    id = "slist",
                    viewId = "android:id/list",
                    className = "androidx.recyclerview.widget.RecyclerView",
                    text = null,
                    contentDesc = null,
                    bounds = CrawlerTreeTools.RawBounds(0, 180, 1080, 2000),
                    clickable = false,
                    checked = null,
                    visible = true,
                    isPassword = false,
                    scrollable = true,
                    indexInParent = 0,
                    parentClassName = "FrameLayout",
                    parentViewId = null,
                    childClassSignature = "LinearLayout,LinearLayout,LinearLayout",
                    children = listOf(
                        CrawlerTreeTools.RawTreeNode("n1", null, "android.widget.LinearLayout", "Conversation tones", null, CrawlerTreeTools.RawBounds(0, 200, 1080, 340), true, null, true, false, false, 0, "RecyclerView", null, "TextView,Switch", listOf(
                            CrawlerTreeTools.RawTreeNode("sw1", null, "android.widget.Switch", null, null, CrawlerTreeTools.RawBounds(900, 230, 1040, 310), true, true, true, false, false, 0, "LinearLayout", null, ""),
                        )),
                        CrawlerTreeTools.RawTreeNode("n2", null, "android.widget.LinearLayout", "Notification tone", null, CrawlerTreeTools.RawBounds(0, 350, 1080, 490), true, null, true, false, false, 1, "RecyclerView", null, "TextView"),
                        CrawlerTreeTools.RawTreeNode("n3", null, "android.widget.LinearLayout", "Vibrate", null, CrawlerTreeTools.RawBounds(0, 500, 1080, 640), true, null, true, false, false, 2, "RecyclerView", null, "TextView"),
                    ),
                ),
            ),
        )
        val settingsAnalyzed = CrawlerTreeTools.analyzeScreen("s2", app, "NotificationsSettings", settingsRoot, 1080f, 2400f)!!
        assertEquals(2, settingsAnalyzed.clickCandidates.size) // Notification tone & Vibrate only; Conversation tones + switch is terminal!
        assertEquals(2, settingsAnalyzed.terminalCount) // Switch node + wrapping row

        // 3. Password / OTP sensitive screen -> flagged sensitive and produces zero clickCandidates
        val otpRoot = CrawlerTreeTools.RawTreeNode(
            id = "otp",
            viewId = null,
            className = "android.widget.FrameLayout",
            text = "Enter your UPI PIN to continue",
            contentDesc = null,
            bounds = CrawlerTreeTools.RawBounds(0, 0, 1080, 2400),
            clickable = true,
            checked = null,
            visible = true,
            isPassword = false,
            scrollable = false,
            indexInParent = 0,
            parentClassName = null,
            parentViewId = null,
            childClassSignature = "EditText",
        )
        val otpAnalyzed = CrawlerTreeTools.analyzeScreen("s3", app, "PinActivity", otpRoot, 1080f, 2400f)!!
        assertTrue(otpAnalyzed.screenDto.isSensitive)
        assertTrue(otpAnalyzed.clickCandidates.isEmpty())
    }

    @Test
    fun releaseBuildSources_never_reference_or_include_crawler_classes() {
        val projectAppDir = File(System.getProperty("user.dir") ?: ".").let { cwd ->
            when {
                File(cwd, "src/main").exists() -> cwd
                File(cwd, "mobile/android/app/src/main").exists() -> File(cwd, "mobile/android/app")
                else -> error("Could not locate mobile/android/app from $cwd")
            }
        }
        val mainDir = File(projectAppDir, "src/main")
        val debugDir = File(projectAppDir, "src/debug")
        val releaseDir = File(projectAppDir, "src/release")

        assertTrue("Expected crawler sources in src/debug/kotlin/ai/saarthi/crawl", File(debugDir, "kotlin/ai/saarthi/crawl/ScreenCrawler.kt").exists())
        assertTrue("Expected debug-only manifest receiver", File(debugDir, "AndroidManifest.xml").readText().contains("CrawlBroadcastReceiver"))

        val forbiddenTokens = listOf(
            "ai.saarthi.crawl",
            "ScreenCrawler",
            "CrawlBroadcastReceiver",
            "ACTION_START_CRAWL",
            "CrawlBlocklist",
        )
        for (dir in listOfNotNull(mainDir, releaseDir.takeIf { it.exists() })) {
            dir.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "xml" || it.extension == "java") }.forEach { f ->
                val txt = f.readText()
                for (tok in forbiddenTokens) {
                    assertFalse("Forbidden debug crawler token '$tok' found in non-debug file ${f.path}", txt.contains(tok))
                }
            }
        }
    }
}
