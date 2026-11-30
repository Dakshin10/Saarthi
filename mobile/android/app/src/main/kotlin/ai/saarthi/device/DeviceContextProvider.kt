package ai.saarthi.device

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.pm.PackageInfoCompat
import java.util.Locale

/**
 * Builds a [DeviceContext] from PackageManager without requiring QUERY_ALL_PACKAGES.
 * Distinguishes discovery failure from genuine absence.
 */
object DeviceContextProvider {

    fun detectOemFamily(
        manufacturer: String = Build.MANUFACTURER ?: "",
        brand: String = Build.BRAND ?: "",
    ): String {
        val combined = "$manufacturer $brand".lowercase(Locale.ROOT)
        return when {
            "samsung" in combined -> "samsung"
            listOf("xiaomi", "redmi", "poco").any { it in combined } -> "xiaomi"
            listOf("oppo", "realme", "oneplus").any { it in combined } -> "oppo_realme"
            listOf("vivo", "iqoo").any { it in combined } -> "vivo"
            "google" in combined || "pixel" in combined -> "pixel"
            else -> "aosp"
        }
    }

    fun detectOsSkin(
        oemFamily: String,
        display: String = Build.DISPLAY ?: "",
    ): String {
        val low = display.lowercase(Locale.ROOT)
        return when (oemFamily) {
            "samsung" -> "one_ui"
            "xiaomi" -> if ("os" in low || "hyper" in low) "hyperos" else "miui"
            "oppo_realme" -> "coloros_realmeui"
            "vivo" -> if ("origin" in low) "originos" else "funtouch"
            else -> "stock"
        }
    }

    fun currentUiLocale(locale: Locale = Locale.getDefault()): String {
        val tag = runCatching { locale.toLanguageTag() }.getOrDefault("").trim()
        if (tag.isNotBlank() && tag != "und") return tag
        return locale.language.ifBlank { "en" }
    }

    fun getAppVersionCode(packageManager: PackageManager, packageName: String): Long =
        runCatching {
            val info = packageManager.getPackageInfo(packageName, 0)
            PackageInfoCompat.getLongVersionCode(info)
        }.getOrDefault(0L)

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
        listOf("subtitle", "subtitles", "caption", "captions", "closed caption") to Settings.ACTION_CAPTIONING_SETTINGS,
        listOf("notification") to if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Settings.ACTION_ALL_APPS_NOTIFICATION_SETTINGS
        } else {
            Settings.ACTION_SETTINGS
        },
    )

    private val PANEL_FAST_PATHS: List<Triple<List<String>, String, String>> = listOf(
        Triple(listOf("wi-fi", "wifi"), "android.settings.panel.action.WIFI", Settings.ACTION_WIFI_SETTINGS),
        Triple(listOf("volume", "ringtone", "sound"), "android.settings.panel.action.VOLUME", Settings.ACTION_SOUND_SETTINGS),
        Triple(
            listOf("mobile data", "internet"),
            "android.settings.panel.action.INTERNET_CONNECTIVITY",
            Settings.ACTION_WIRELESS_SETTINGS,
        ),
    )

    fun invalidateCache() {
        cachedContext = null
    }

    data class FastPathSpec(
        val action: String,
        val fallbackAction: String = Settings.ACTION_SETTINGS,
        val extras: Map<String, String> = emptyMap(),
    )

    /**
     * Pure-Kotlin fast-path specification resolver (unit-testable without Robolectric).
     */
    fun resolveFastPathSpec(
        query: String,
        targetPackage: String? = null,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): FastPathSpec? {
        val lower = query.trim().lowercase()
        if (lower.isEmpty()) return null

        if ("notification" in lower && !targetPackage.isNullOrBlank() && sdkInt >= Build.VERSION_CODES.O) {
            return FastPathSpec(
                action = Settings.ACTION_APP_NOTIFICATION_SETTINGS,
                fallbackAction = Settings.ACTION_ALL_APPS_NOTIFICATION_SETTINGS,
                extras = mapOf(Settings.EXTRA_APP_PACKAGE to targetPackage),
            )
        }

        val panelMatch = PANEL_FAST_PATHS.firstOrNull { (kws, _, _) ->
            kws.any { kw ->
                Regex("(^|[^a-z0-9])${Regex.escape(kw)}([^a-z0-9]|\$)").containsMatchIn(lower)
            }
        }
        if (panelMatch != null) {
            val primaryAction = if (sdkInt >= Build.VERSION_CODES.Q) panelMatch.second else panelMatch.third
            return FastPathSpec(action = primaryAction, fallbackAction = panelMatch.third)
        }

        val action = resolveSettingsAction(query, null) ?: return null
        return FastPathSpec(action = action, fallbackAction = Settings.ACTION_SETTINGS)
    }

    /**
     * Maps system-feature queries to a verified Intent (supporting API 29+ Settings Panels
     * and APP_NOTIFICATION_SETTINGS extras), falling back to ACTION_SETTINGS when unresolvable.
     */
    fun resolveFastPathIntent(
        query: String,
        targetPackage: String? = null,
        packageManager: PackageManager? = null,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): Intent? {
        val spec = resolveFastPathSpec(query, targetPackage, sdkInt) ?: return null
        val intent = Intent(spec.action)
        for ((k, v) in spec.extras) {
            intent.putExtra(k, v)
        }
        if (packageManager == null || packageManager.resolveActivity(intent, 0) != null) {
            return intent
        }
        val fallback = Intent(spec.fallbackAction)
        if (packageManager.resolveActivity(fallback, 0) != null) {
            return fallback
        }
        return Intent(Settings.ACTION_SETTINGS)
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

        val oemFamily = detectOemFamily()
        val osBuild = Build.DISPLAY ?: ""
        val osSkin = detectOsSkin(oemFamily, osBuild)
        val uiLocale = currentUiLocale()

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
                    versionCode = getAppVersionCode(pm, pkg),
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
            oemFamily = oemFamily,
            osSkin = osSkin,
            uiLocale = uiLocale,
            osBuild = osBuild,
        ).also { ctx ->
            if (!ctx.discoveryFailed) {
                cachedContext = ctx
            }
        }
    }
}
