package ai.saarthi.safety

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local cache of sensitive and remote-access package denylists fetched from /v1/safety/config.
 * Always provides built-in fallback defaults so sensitive-screen detection never waits on network.
 */
object SafetyConfigCache {
    private const val PREFS_NAME = "saarthi_safety_cache"
    private const val KEY_SENSITIVE_PKGS = "sensitive_packages"
    private const val KEY_REMOTE_PKGS = "remote_access_packages"
    private const val KEY_KEYWORDS = "sensitive_keywords"

    val DEFAULT_SENSITIVE_PACKAGES: Set<String> = setOf(
        "com.google.android.apps.nbu.paisa.user", // Google Pay
        "com.phonepe.app", // PhonePe
        "net.one97.paytm", // Paytm
        "in.org.npci.upiapp", // BHIM
        "com.amazon.mShop.android.shopping", // Amazon Pay
        "com.sbi.lotusintouch", // YONO SBI
        "com.snapwork.hdfc", // HDFC Bank
        "com.csam.icici.bank.imobile", // ICICI iMobile
        "com.axis.mobile", // Axis Mobile
        "com.msf.kbank.mobile", // Kotak
        "in.gov.uidai.mAadhaarPlus", // mAadhaar
        "com.digilocker.android", // DigiLocker
    )

    val DEFAULT_REMOTE_ACCESS_PACKAGES: Set<String> = setOf(
        "com.anydesk.anydeskandroid",
        "com.teamviewer.teamviewer.market.mobile",
        "com.teamviewer.quicksupport.market",
        "com.rustdesk.rustdesk",
        "com.sand.airdroid",
    )

    val DEFAULT_SENSITIVE_KEYWORDS: Set<String> = setOf(
        "pin", "otp", "password", "cvv", "upi", "aadhaar",
        "பின்", "கடவுச்சொல்",
        "ओटीपी", "पिन", "पासवर्ड", "यूपीआई", "आधार",
    )

    @Volatile
    var sensitivePackages: Set<String> = DEFAULT_SENSITIVE_PACKAGES
        private set

    @Volatile
    var remoteAccessPackages: Set<String> = DEFAULT_REMOTE_ACCESS_PACKAGES
        private set

    @Volatile
    var sensitiveKeywords: Set<String> = DEFAULT_SENSITIVE_KEYWORDS
        private set

    fun updateFromJson(context: Context?, json: JSONObject) {
        val sens = jsonArrayToSet(json.optJSONArray("sensitive_packages"))
        val remote = jsonArrayToSet(json.optJSONArray("remote_access_packages"))
        val kws = jsonArrayToSet(json.optJSONArray("sensitive_keywords"))

        if (sens.isNotEmpty()) sensitivePackages = DEFAULT_SENSITIVE_PACKAGES + sens
        if (remote.isNotEmpty()) remoteAccessPackages = DEFAULT_REMOTE_ACCESS_PACKAGES + remote
        if (kws.isNotEmpty()) sensitiveKeywords = DEFAULT_SENSITIVE_KEYWORDS + kws

        if (context != null) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().apply {
                putStringSet(KEY_SENSITIVE_PKGS, sensitivePackages)
                putStringSet(KEY_REMOTE_PKGS, remoteAccessPackages)
                putStringSet(KEY_KEYWORDS, sensitiveKeywords)
                apply()
            }
        }
    }

    fun loadFromPrefs(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.getStringSet(KEY_SENSITIVE_PKGS, null)?.let {
            if (it.isNotEmpty()) sensitivePackages = DEFAULT_SENSITIVE_PACKAGES + it
        }
        prefs.getStringSet(KEY_REMOTE_PKGS, null)?.let {
            if (it.isNotEmpty()) remoteAccessPackages = DEFAULT_REMOTE_ACCESS_PACKAGES + it
        }
        prefs.getStringSet(KEY_KEYWORDS, null)?.let {
            if (it.isNotEmpty()) sensitiveKeywords = DEFAULT_SENSITIVE_KEYWORDS + it
        }
    }

    private fun jsonArrayToSet(arr: JSONArray?): Set<String> {
        if (arr == null) return emptySet()
        return buildSet {
            for (i in 0 until arr.length()) {
                arr.optString(i).trim().takeIf { it.isNotEmpty() }?.let { add(it) }
            }
        }
    }
}
