package ai.saarthi.device

/** Where a device-level app claim came from. */
enum class Evidence {
    PACKAGE_MANAGER,
    LAUNCH_INTENT_RESOLUTION,
    CURRENT_SCREEN,
    USER_PROVIDED,
    UNKNOWN,
}

enum class Availability {
    /** Verified installed via PackageManager. Safe to launch if user requested it. */
    KNOWN_PRESENT,

    /** Checked explicitly (within <queries> or complete inventory) and confirmed absent. */
    KNOWN_ABSENT_WITHIN_VISIBLE_SET,

    /** Hidden by Android package visibility; never claim it is absent. */
    UNKNOWN_DUE_TO_PACKAGE_VISIBILITY,
}

data class DeviceApp(
    val label: String,
    val packageName: String,
    val launchable: Boolean,
    val enabled: Boolean = true,
    val versionCode: Long = 0L,
)

data class AppResolution(
    val query: String,
    val availability: Availability,
    val matches: List<DeviceApp>,
    val evidence: Evidence,
) {
    val single: DeviceApp? get() = matches.singleOrNull()
    val isAmbiguous: Boolean get() = matches.size > 1

    fun humanStatus(): String = when (availability) {
        Availability.KNOWN_PRESENT ->
            if (isAmbiguous) "several apps match \"$query\"" else "\"$query\" is installed"
        Availability.KNOWN_ABSENT_WITHIN_VISIBLE_SET -> "\"$query\" is not installed"
        Availability.UNKNOWN_DUE_TO_PACKAGE_VISIBILITY -> "I couldn't verify whether \"$query\" is installed"
    }
}

/**
 * Pure-Kotlin snapshot of installed/visible apps on the device.
 */
data class DeviceContext(
    val apps: List<DeviceApp>,
    val visiblePackages: Set<String>,
    val evidenceSource: Evidence,
    val timestampMs: Long,
    val discoveryFailed: Boolean = false,
    val knownLabelToPackage: Map<String, String> = emptyMap(),
    val inventoryIsComplete: Boolean = false,
    val oemFamily: String = "aosp",
    val osSkin: String = "stock",
    val uiLocale: String = "en",
    val osBuild: String = "",
) {
    fun resolveApp(
        query: String,
        knownLabelToPackage: Map<String, String> = this.knownLabelToPackage,
    ): AppResolution {
        val q = query.trim().lowercase()
        if (q.isEmpty()) {
            return AppResolution(query, Availability.UNKNOWN_DUE_TO_PACKAGE_VISIBILITY, emptyList(), Evidence.UNKNOWN)
        }

        val exact = apps.filter { it.label.lowercase() == q }
        if (exact.isNotEmpty()) {
            return AppResolution(query, Availability.KNOWN_PRESENT, exact, evidenceSource)
        }

        val substring = apps.filter {
            val lbl = it.label.lowercase()
            lbl.contains(q) || q.contains(lbl)
        }
        if (substring.isNotEmpty()) {
            return AppResolution(query, Availability.KNOWN_PRESENT, substring, evidenceSource)
        }

        val expectedPackage = knownLabelToPackage.entries
            .firstOrNull { (label, _) ->
                val l = label.lowercase()
                l == q || l.contains(q)
            }?.value
        if (expectedPackage != null && expectedPackage in visiblePackages) {
            return AppResolution(query, Availability.KNOWN_ABSENT_WITHIN_VISIBLE_SET, emptyList(), Evidence.PACKAGE_MANAGER)
        }

        if (inventoryIsComplete) {
            return AppResolution(query, Availability.KNOWN_ABSENT_WITHIN_VISIBLE_SET, emptyList(), Evidence.PACKAGE_MANAGER)
        }

        return AppResolution(query, Availability.UNKNOWN_DUE_TO_PACKAGE_VISIBILITY, emptyList(), Evidence.UNKNOWN)
    }

    /**
     * Finds the best installed launcher app mentioned inside a natural-language user utterance.
     * Prefers longest exact word-boundary label matches so "WhatsApp Business" beats "WhatsApp".
     */
    fun findAppInUtterance(utterance: String): DeviceApp? {
        val lower = utterance.trim().lowercase()
        if (lower.isEmpty()) return null
        return apps
            .asSequence()
            .filter { it.launchable && it.enabled && it.label.trim().length >= 2 }
            .sortedByDescending { it.label.trim().length }
            .firstOrNull { app ->
                val lbl = app.label.trim().lowercase()
                val pattern = Regex("(^|[^\\p{L}\\p{N}])${Regex.escape(lbl)}([^\\p{L}\\p{N}]|\$)")
                pattern.containsMatchIn(lower)
            }
    }

    fun toPromptText(limit: Int = 24): String = buildString {
        append("Installed visible apps (${apps.size}): ")
        if (apps.isEmpty()) {
            append(if (discoveryFailed) "discovery failed" else "none discovered")
        } else {
            append(apps.take(limit).joinToString(", ") { "${it.label} (${it.packageName})" })
        }
    }
}
