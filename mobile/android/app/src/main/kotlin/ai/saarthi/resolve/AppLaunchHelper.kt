package ai.saarthi.resolve

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri

/**
 * Phase 8: App launch, home-screen drawer hint, and not-installed Play Store fallback.
 */
object AppLaunchHelper {

    enum class AppLaunchStatus {
        FOUND_INSTALLED,
        NOT_INSTALLED,
    }

    data class AppLaunchPlan(
        val status: AppLaunchStatus,
        val packageName: String,
        val hasLaunchIntent: Boolean,
        val playStoreUri: String,
        val instruction: String,
        val actionButtonLabel: String,
        val launchIntent: Intent? = null,
    )

    fun buildPlayStoreIntent(packageName: String): Intent {
        return Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$packageName")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun inspectApp(
        packageManager: PackageManager,
        packageName: String,
        appLabel: String,
        language: String = "en",
        onHomeScreen: Boolean = false,
    ): AppLaunchPlan {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return inspectLaunchResult(
            isInstalled = launchIntent != null,
            launchIntent = launchIntent,
            packageName = packageName,
            appLabel = appLabel,
            language = language,
            onHomeScreen = onHomeScreen,
        )
    }

    fun inspectLaunchResult(
        isInstalled: Boolean,
        launchIntent: Intent? = null,
        packageName: String,
        appLabel: String,
        language: String = "en",
        onHomeScreen: Boolean = false,
    ): AppLaunchPlan {
        val playStoreUri = "market://details?id=$packageName"
        if (isInstalled) {
            val instruction = when (language) {
                "ta" -> if (onHomeScreen) {
                    "$appLabel திறக்க 'நானே திறக்கிறேன்' அழுத்துங்கள் அல்லது மேலே ஸ்வைப் செய்யுங்கள்"
                } else {
                    "$appLabel திறக்க அழுத்துங்கள்"
                }
                "hi" -> if (onHomeScreen) {
                    "$appLabel खोलने के लिए 'मेरे लिए खोलें' दबाएँ या ऊपर स्वाइप करें"
                } else {
                    "$appLabel खोलने के लिए दबाएँ"
                }
                else -> if (onHomeScreen) {
                    "Swipe up to see all apps, or tap Open it for me"
                } else {
                    "Tap Open it for me to open $appLabel"
                }
            }
            val btnLabel = when (language) {
                "ta" -> "நானே திறக்கிறேன்"
                "hi" -> "मेरे लिए खोलें"
                else -> "Open it for me"
            }
            return AppLaunchPlan(
                status = AppLaunchStatus.FOUND_INSTALLED,
                packageName = packageName,
                hasLaunchIntent = true,
                playStoreUri = playStoreUri,
                instruction = instruction,
                actionButtonLabel = btnLabel,
                launchIntent = launchIntent,
            )
        }

        val notInstalledMsg = when (language) {
            "ta" -> "$appLabel போனில் இல்லை. Play Store-ல் நிறுவலாமா?"
            "hi" -> "$appLabel फ़ोन में नहीं है। Play Store से इंस्टॉल करें?"
            else -> "$appLabel is not installed. Open Play Store to install?"
        }
        val installBtn = when (language) {
            "ta" -> "Play Store திற"
            "hi" -> "Play Store खोलें"
            else -> "Open Play Store"
        }
        return AppLaunchPlan(
            status = AppLaunchStatus.NOT_INSTALLED,
            packageName = packageName,
            hasLaunchIntent = false,
            playStoreUri = playStoreUri,
            instruction = notInstalledMsg,
            actionButtonLabel = installBtn,
            launchIntent = null,
        )
    }

    fun launchOrOpenStore(context: Context, plan: AppLaunchPlan): Boolean {
        val intent = if (plan.status == AppLaunchStatus.FOUND_INSTALLED) {
            plan.launchIntent ?: buildPlayStoreIntent(plan.packageName)
        } else {
            buildPlayStoreIntent(plan.packageName)
        }
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}
