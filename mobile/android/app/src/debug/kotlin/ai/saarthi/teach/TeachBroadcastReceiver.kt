package ai.saarthi.teach

import ai.saarthi.device.DeviceContextProvider
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Debug-only adb broadcast receiver for Teach Mode:
 *   adb shell am broadcast -a ai.saarthi.teach.START --es seed_task_id ... --es package ...
 *   adb shell am broadcast -a ai.saarthi.teach.STOP
 *   adb shell am broadcast -a ai.saarthi.teach.UPLOAD --es backend_url ... --es admin_jwt ...
 */
class TeachBroadcastReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_START -> {
                val seedTaskId = intent.getStringExtra("seed_task_id")
                val pkg = intent.getStringExtra("package") ?: "com.android.settings"
                val oem = DeviceContextProvider.detectOemFamily()
                val osBuild = Build.DISPLAY ?: ""
                val skin = DeviceContextProvider.detectOsSkin(oem, osBuild)
                val locale = DeviceContextProvider.currentUiLocale()
                val verCode = DeviceContextProvider.getAppVersionCode(context.packageManager, pkg)
                recorder.start(
                    seedTaskId = seedTaskId,
                    packageName = pkg,
                    oemFamily = oem,
                    osSkin = skin,
                    osBuild = osBuild,
                    uiLocale = locale,
                    appVersionCode = verCode,
                )
                Log.i(TAG, "Teach session started task=$seedTaskId pkg=$pkg oem=$oem locale=$locale")
            }

            ACTION_STOP -> {
                val payload = recorder.finish()
                lastPayload = payload
                if (payload != null) {
                    val file = File(context.cacheDir, "teach_last_recording.json")
                    file.writeText(payload.toJson().toString(2))
                    Log.i(TAG, "Teach session stopped -> ${file.absolutePath}")
                }
            }

            ACTION_UPLOAD -> {
                val payload = lastPayload ?: recorder.finish() ?: return
                val baseUrl = intent.getStringExtra("backend_url") ?: "http://127.0.0.1:8010"
                val adminJwt = intent.getStringExtra("admin_jwt") ?: ""
                val pending = goAsync()
                Thread {
                    try {
                        val client = OkHttpClient.Builder()
                            .connectTimeout(5, TimeUnit.SECONDS)
                            .readTimeout(10, TimeUnit.SECONDS)
                            .build()
                        val media = "application/json; charset=utf-8".toMediaType()
                        val reqBuilder = Request.Builder()
                            .url("${baseUrl.trimEnd('/')}/v1/nav/teach")
                            .post(payload.toJson().toString().toRequestBody(media))
                        if (adminJwt.isNotBlank()) {
                            reqBuilder.header("Authorization", "Bearer $adminJwt")
                        }
                        client.newCall(reqBuilder.build()).execute().use { resp ->
                            Log.i(TAG, "Teach upload status=${resp.code}")
                        }
                    } catch (t: Throwable) {
                        Log.w(TAG, "Teach upload failed: ${t.message}")
                    } finally {
                        pending.finish()
                    }
                }.start()
            }
        }
    }

    companion object {
        private const val TAG = "SaarthiTeach"
        const val ACTION_START = "ai.saarthi.teach.START"
        const val ACTION_STOP = "ai.saarthi.teach.STOP"
        const val ACTION_UPLOAD = "ai.saarthi.teach.UPLOAD"

        val recorder = TeachRecorder()

        @Volatile
        var lastPayload: TeachRecordingPayload? = null
    }
}
