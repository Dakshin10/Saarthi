package ai.saarthi.device

import android.os.Build
import android.provider.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class FastPathTest {

    @Test
    fun resolveFastPathSpecHandlesPanelsCaptioningAndAppNotifications() {
        val wifiPanel = DeviceContextProvider.resolveFastPathSpec(
            "connect to wifi",
            sdkInt = Build.VERSION_CODES.Q,
        )
        assertNotNull(wifiPanel)
        assertEquals("android.settings.panel.action.WIFI", wifiPanel!!.action)
        assertEquals(Settings.ACTION_WIFI_SETTINGS, wifiPanel.fallbackAction)

        val wifiLegacy = DeviceContextProvider.resolveFastPathSpec(
            "connect to wifi",
            sdkInt = Build.VERSION_CODES.P,
        )
        assertNotNull(wifiLegacy)
        assertEquals(Settings.ACTION_WIFI_SETTINGS, wifiLegacy!!.action)

        val caption = DeviceContextProvider.resolveFastPathSpec("make subtitles bigger")
        assertNotNull(caption)
        assertEquals(Settings.ACTION_CAPTIONING_SETTINGS, caption!!.action)

        val notif = DeviceContextProvider.resolveFastPathSpec(
            "stop notifications from this app",
            targetPackage = "com.whatsapp",
            sdkInt = Build.VERSION_CODES.O,
        )
        assertNotNull(notif)
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, notif!!.action)
        assertEquals("com.whatsapp", notif.extras[Settings.EXTRA_APP_PACKAGE])

        assertNull(DeviceContextProvider.resolveFastPathSpec("play a song on spotify"))
    }
}
