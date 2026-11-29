package ai.saarthi.device

import android.content.Context
import android.content.Intent
import android.os.SystemClock

/**
 * Builds a [DeviceContext] from PackageManager without requiring QUERY_ALL_PACKAGES.
 * Distinguishes discovery failure from genuine absence.
 */
object DeviceContextProvider {

    val KNOWN_APP_PACKAGES: Map<String, String> = mapOf(
        "WhatsApp" to "com.whatsapp",
        "WhatsApp Business" to "com.whatsapp.w4b",
        "Settings" to "com.android.settings",
        "YouTube" to "com.google.android.youtube",
        "Google Pay" to "com.google.android.apps.nbu.paisa.user",
        "PhonePe" to "com.phonepe.app",
        "Paytm" to "net.one97.paytm",
    )

    fun snapshot(context: Context): DeviceContext {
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
        )
    }
}
