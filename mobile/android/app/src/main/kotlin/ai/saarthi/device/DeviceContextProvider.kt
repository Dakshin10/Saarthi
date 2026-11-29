package ai.saarthi.device

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings

/**
 * Builds a [DeviceContext] from PackageManager without requiring QUERY_ALL_PACKAGES.
 * Distinguishes discovery failure from genuine absence.
 */
object DeviceContextProvider {

    private const val CACHE_TTL_MS = 15_000L

    @Volatile
    private var cachedContext: DeviceContext? = null

    val KNOWN_APP_PACKAGES: Map<String, String> = mapOf(
        "WhatsApp" to "com.whatsapp",
        "WhatsApp Business" to "com.whatsapp.w4b",
        "Settings" to "com.android.settings",
        "YouTube" to "com.google.android.youtube",
        "Google Pay" to "com.google.android.apps.nbu.paisa.user",
        "PhonePe" to "com.phonepe.app",
        "Paytm" to "net.one97.paytm",
    )

    private val SETTINGS_KEYWORD_ACTIONS: List<Pair<List<String>, String>> = listOf(
        listOf("bluetooth") to Settings.ACTION_BLUETOOTH_SETTINGS,
        listOf("wi-fi", "wifi") to Settings.ACTION_WIFI_SETTINGS,
        listOf("hotspot", "tether", "mobile network", "sim", "internet", "data usage") to Settings.ACTION_WIRELESS_SETTINGS,
        listOf("airplane", "flight mode") to Settings.ACTION_AIRPLANE_MODE_SETTINGS,
        listOf("brightness", "dark mode", "night light", "display", "screen timeout", "font size", "text size", "wallpaper") to Settings.ACTION_DISPLAY_SETTINGS,
        listOf("volume", "sound", "ringtone", "vibrate", "do not disturb", "dnd", "silent") to Settings.ACTION_SOUND_SETTINGS,
        listOf("battery", "power saver") to Settings.ACTION_BATTERY_SAVER_SETTINGS,
        listOf("storage", "memory", "space") to Settings.ACTION_INTERNAL_STORAGE_SETTINGS,
        listOf("location", "gps") to Settings.ACTION_LOCATION_SOURCE_SETTINGS,
        listOf("accessibility", "talkback", "magnification") to Settings.ACTION_ACCESSIBILITY_SETTINGS,
        listOf("privacy", "permission") to Settings.ACTION_PRIVACY_SETTINGS,
        listOf("security", "fingerprint", "face lock", "screen lock", "pin lock") to Settings.ACTION_SECURITY_SETTINGS,
        listOf("date", "time zone", "timezone") to Settings.ACTION_DATE_SETTINGS,
        listOf("language", "keyboard", "input method") to Settings.ACTION_LOCALE_SETTINGS,
        listOf("default apps", "manage apps", "uninstall", "app info", "clear cache", "app permissions", "force stop") to Settings.ACTION_APPLICATION_SETTINGS,
        listOf("notification") to if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Settings.ACTION_ALL_APPS_NOTIFICATION_SETTINGS
        } else {
            Settings.ACTION_SETTINGS
        },
    )

    fun invalidateCache() {
        cachedContext = null
    }

    /**
     * Maps system-feature queries (e.g. "Turn on Bluetooth") to a verified Android Settings
     * Intent action only if an external app wasn't explicitly named.
     */
    fun resolveSettingsAction(query: String, packageManager: PackageManager? = null): String? {
        val lower = query.trim().lowercase()
        if (lower.isEmpty()) return null
        val matched = SETTINGS_KEYWORD_ACTIONS.firstOrNull { (keywords, _) ->
            keywords.any { kw ->
                Regex("(^|[^a-z0-9])${Regex.escape(kw)}([^a-z0-9]|\$)").containsMatchIn(lower)
            }
        }?.second ?: return null
        if (packageManager == null) return matched
        val intent = Intent(matched)
        return if (packageManager.resolveActivity(intent, 0) != null) matched else Settings.ACTION_SETTINGS
    }

    fun snapshot(context: Context, forceRefresh: Boolean = false): DeviceContext {
        val now = SystemClock.uptimeMillis()
        val cached = cachedContext
        if (!forceRefresh && cached != null && (now - cached.timestampMs) <= CACHE_TTL_MS && !cached.discoveryFailed) {
            return cached
        }
        val pm = context.packageManager
        var discoveryFailed = false

        val discovered = try {
            val main = Intent(Intent.ACTION_MAIN, null).addCategory(Intent.CATEGORY_LAUNCHER)
            pm.queryIntentActivities(main, 0).mapNotNull { info ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                if (pkg == context.packageName) return@mapNotNull null
                DeviceApp(
                    label = runCatching { info.loadLabel(pm).toString() }.getOrDefault(pkg),
                    packageName = pkg,
                    launchable = runCatching { pm.getLaunchIntentForPackage(pkg) != null }.getOrDefault(false),
                    enabled = true,
                )
            }.distinctBy { it.packageName }
        } catch (_: Exception) {
            discoveryFailed = true
            emptyList()
        }

        val checkedAbsent = if (discoveryFailed) {
            emptySet()
        } else {
            KNOWN_APP_PACKAGES.values
                .filter { pkg -> discovered.none { it.packageName == pkg } }
                .filter { pkg -> runCatching { pm.getLaunchIntentForPackage(pkg) }.getOrNull() == null }
                .toSet()
        }

        return DeviceContext(
            apps = discovered,
            visiblePackages = discovered.map { it.packageName }.toSet() + checkedAbsent,
            evidenceSource = if (discoveryFailed || (discovered.isEmpty() && checkedAbsent.isEmpty())) {
                Evidence.UNKNOWN
            } else {
                Evidence.PACKAGE_MANAGER
            },
            timestampMs = SystemClock.uptimeMillis(),
            discoveryFailed = discoveryFailed,
            knownLabelToPackage = KNOWN_APP_PACKAGES,
            inventoryIsComplete = false,
        ).also { ctx ->
            if (!ctx.discoveryFailed) {
                cachedContext = ctx
            }
        }
    }
}
