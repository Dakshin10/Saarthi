package ai.saarthi.device

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class DeviceContextOemTest {

    @Test
    fun `detectOemFamily normalizes major Indian OEMs`() {
        assertEquals("samsung", DeviceContextProvider.detectOemFamily("samsung", "samsung"))
        assertEquals("xiaomi", DeviceContextProvider.detectOemFamily("Xiaomi", "Redmi"))
        assertEquals("xiaomi", DeviceContextProvider.detectOemFamily("Xiaomi", "POCO"))
        assertEquals("oppo_realme", DeviceContextProvider.detectOemFamily("OPPO", "realme"))
        assertEquals("oppo_realme", DeviceContextProvider.detectOemFamily("OnePlus", "OnePlus"))
        assertEquals("vivo", DeviceContextProvider.detectOemFamily("vivo", "iQOO"))
        assertEquals("pixel", DeviceContextProvider.detectOemFamily("Google", "google"))
        assertEquals("aosp", DeviceContextProvider.detectOemFamily("Generic", "aosp"))
    }

    @Test
    fun `detectOsSkin infers skin from OEM and build display`() {
        assertEquals("one_ui", DeviceContextProvider.detectOsSkin("samsung", "UP1A.231005"))
        assertEquals("hyperos", DeviceContextProvider.detectOsSkin("xiaomi", "OS2.0.3.0.VNMINXM"))
        assertEquals("miui", DeviceContextProvider.detectOsSkin("xiaomi", "TKQ1.221114.001"))
        assertEquals("coloros_realmeui", DeviceContextProvider.detectOsSkin("oppo_realme", "RMX3890"))
        assertEquals("originos", DeviceContextProvider.detectOsSkin("vivo", "OriginOS 6.0"))
        assertEquals("funtouch", DeviceContextProvider.detectOsSkin("vivo", "PD2324F_EX"))
        assertEquals("stock", DeviceContextProvider.detectOsSkin("pixel", "AP2A.240905.003"))
    }

    @Test
    fun `currentUiLocale returns BCP-47 tag`() {
        assertEquals("ta-IN", DeviceContextProvider.currentUiLocale(Locale("ta", "IN")))
        assertEquals("hi-IN", DeviceContextProvider.currentUiLocale(Locale("hi", "IN")))
    }
}
