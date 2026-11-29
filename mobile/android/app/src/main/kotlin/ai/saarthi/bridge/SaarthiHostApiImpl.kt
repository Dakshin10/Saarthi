package ai.saarthi.bridge

import ai.saarthi.accessibility.SaarthiAccessibilityService
import ai.saarthi.overlay.FloatingOverlayService
import ai.saarthi.session.SessionCoordinator
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import org.json.JSONArray
import org.json.JSONObject

/**
 * SaarthiHostApiImpl — bridges Flutter UI to Android Accessibility,
 * FloatingOverlayService, and system settings screens.
 */
class SaarthiHostApiImpl(
    private val context: Context,
    private val coordinator: SessionCoordinator,
) {
    companion object {
        const val CHANNEL = "ai.saarthi/host"
    }

    fun register(engine: FlutterEngine) {
        val channel = MethodChannel(engine.dartExecutor.binaryMessenger, CHANNEL)
        FloatingOverlayService.voiceEventListener = object : FloatingOverlayService.Companion.VoiceEventListener {
            override fun onVoiceState(state: String) {
                channel.invokeMethod("onVoiceState", mapOf("state" to state))
            }

            override fun onVoiceTranscript(text: String, language: String?, provider: String) {
                channel.invokeMethod(
                    "onVoiceTranscript",
                    mapOf("text" to text, "language" to language, "provider" to provider),
                )
            }

            override fun onVoiceError(code: String, provider: String) {
                channel.invokeMethod(
                    "onVoiceError",
                    mapOf("code" to code, "provider" to provider),
                )
            }
        }
        channel.setMethodCallHandler { call, result ->
            when (call.method) {
                "startGuidance" -> {
                    val rawSteps = call.argument<List<Map<String, Any?>>>("steps") ?: emptyList()
                    val stepsJson = JSONArray(rawSteps.map { mapToJson(it) }).toString()
                    val language = call.argument<String>("language") ?: "en"
                    val completionText = call.argument<String>("completionText") ?: ""
                    val targetPkg = call.argument<String>("package")
                    val launchOnStart = call.argument<Boolean>("launchTargetOnStart") ?: false
                    val backendUrl = call.argument<String>("backendUrl")
                    val sessionId = call.argument<String>("sessionId")
                    val deviceJwt = call.argument<String>("deviceJwt")
                    val eventSeq = call.argument<Int>("eventSeq") ?: 0

                    FloatingOverlayService.startGuidance(
                        context = context,
                        stepsJson = stepsJson,
                        language = language,
                        completionText = completionText,
                        backendUrl = backendUrl,
                        sessionId = sessionId,
                        deviceJwt = deviceJwt,
                        eventSeq = eventSeq,
                    )

                    if (!targetPkg.isNullOrBlank()) {
                        coordinator.authorizePackage(targetPkg)
                    }
                    if (launchOnStart && !targetPkg.isNullOrBlank() && coordinator.isPackageAuthorized(targetPkg)) {
                        launchPackage(targetPkg)
                    } else {
                        // Go to Home Launcher so Step 1 highlights the app icon (e.g. WhatsApp)
                        val home = Intent(Intent.ACTION_MAIN).apply {
                            addCategory(Intent.CATEGORY_HOME)
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                        }
                        context.startActivity(home)
                    }
                    result.success(true)
                }
                "stopGuidance" -> {
                    FloatingOverlayService.stop(context)
                    result.success(true)
                }
                "showFloatingBubble" -> {
                    val language = call.argument<String>("language")
                    val backendUrl = call.argument<String>("backendUrl")
                    val deviceJwt = call.argument<String>("deviceJwt")
                    if (SaarthiAccessibilityService.instance != null || Settings.canDrawOverlays(context)) {
                        FloatingOverlayService.startBubble(
                            context = context,
                            language = language,
                            backendUrl = backendUrl,
                            deviceJwt = deviceJwt,
                        )
                        result.success(true)
                    } else {
                        result.success(false)
                    }
                }
                "hideFloatingBubble" -> {
                    FloatingOverlayService.stop(context)
                    result.success(true)
                }
                "startVoice" -> {
                    val language = call.argument<String>("language") ?: "en"
                    val backendUrl = call.argument<String>("backendUrl")
                    val deviceJwt = call.argument<String>("deviceJwt")
                    val wsUrl = call.argument<String>("wsUrl")
                    FloatingOverlayService.startVoice(
                        context = context,
                        language = language,
                        backendUrl = backendUrl,
                        deviceJwt = deviceJwt,
                        wsUrl = wsUrl,
                    )
                    result.success(true)
                }
                "startAndroidFallbackVoice" -> {
                    val language = call.argument<String>("language") ?: "en"
                    FloatingOverlayService.startAndroidFallbackVoice(
                        context = context,
                        language = language,
                    )
                    result.success(true)
                }
                "stopVoice" -> {
                    FloatingOverlayService.stopVoice(context)
                    result.success(true)
                }
                "getPermissionsStatus" -> {
                    val a11yEnabled = SaarthiAccessibilityService.instance != null
                    val overlayEnabled = Settings.canDrawOverlays(context)
                    val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
                    val batteryExempt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        pm.isIgnoringBatteryOptimizations(context.packageName)
                    } else true
                    result.success(
                        mapOf(
                            "accessibility" to a11yEnabled,
                            "overlay" to overlayEnabled,
                            "batteryOptimization" to batteryExempt,
                        )
                    )
                }
                "openAccessibilitySettings" -> {
                    context.startActivity(
                        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                        }
                    )
                    result.success(null)
                }
                "openOverlaySettings" -> {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}"),
                    ).apply { flags = Intent.FLAG_ACTIVITY_NEW_TASK }
                    context.startActivity(intent)
                    result.success(null)
                }
                "openBatteryOptimizationSettings" -> {
                    val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    }
                    context.startActivity(intent)
                    result.success(null)
                }
                "launchPackage" -> {
                    val pkg = call.argument<String>("package")
                    result.success(if (!pkg.isNullOrBlank()) launchPackage(pkg) else false)
                }
                else -> result.notImplemented()
            }
        }
    }

    private fun mapToJson(map: Map<String, Any?>): JSONObject {
        val obj = JSONObject()
        for ((k, v) in map) {
            when (v) {
                null -> obj.put(k, JSONObject.NULL)
                is List<*> -> obj.put(k, JSONArray(v))
                else -> obj.put(k, v)
            }
        }
        return obj
    }

    private fun launchPackage(pkg: String): Boolean {
        val launch = context.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launch)
        return true
    }
}
