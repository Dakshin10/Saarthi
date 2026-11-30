package ai.saarthi.debug

import ai.saarthi.accessibility.SaarthiAccessibilityService
import ai.saarthi.overlay.OverlayManager
import ai.saarthi.screen.Redactor
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * Debug-only Guidance Engine v2 tooling (stripped from release; verifyNoTeachModeInRelease forbids
 * `ai.saarthi.debug` in main/release sources).
 *
 *   adb shell am broadcast -a ai.saarthi.debug.SNAPSHOT_RECORD --es name wa_font_s3
 *       Writes the latest settled snapshot as a replay fixture, every text field passed through
 *       Redactor (PII-safe), to files/replay/<name>.json.
 *   adb shell am broadcast -a ai.saarthi.debug.GUIDANCE_PANEL_ON   (and _OFF)
 *       On-screen panel: state transitions (state, step, top-3 scores, click), counters.
 */
class SnapshotRecorder : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val service = SaarthiAccessibilityService.instance ?: run {
            Log.w(TAG, "Accessibility service not running")
            return
        }
        when (intent.action) {
            ACTION_RECORD -> record(context, service, intent.getStringExtra("name"))
            ACTION_PANEL_ON -> GuidanceDebugPanel.show(service)
            ACTION_PANEL_OFF -> GuidanceDebugPanel.hide()
        }
    }

    private fun record(context: Context, service: SaarthiAccessibilityService, name: String?) {
        val snap = service.latestSettledSnapshotForDebug() ?: run {
            Log.w(TAG, "No settled snapshot yet")
            return
        }
        val redacted = snap.redactedForFixture(Redactor::redactText)
        val fixture = JSONObject()
            .put("format", "saarthi.replay.v1")
            .put("snapshots", JSONArray().put(redacted.toJson()))
            .put("counters", JSONObject(service.guidanceCountersForDebug()))
        val dir = File(context.filesDir, "replay").apply { mkdirs() }
        val safeName = (name ?: "snap_${snap.snapshotId}").replace(Regex("[^A-Za-z0-9_.-]"), "_")
        val out = File(dir, "$safeName.json")
        out.writeText(fixture.toString(2))
        Log.i(TAG, "Recorded redacted fixture: ${out.absolutePath}")
    }

    companion object {
        private const val TAG = "SaarthiSnapshotRecorder"
        const val ACTION_RECORD = "ai.saarthi.debug.SNAPSHOT_RECORD"
        const val ACTION_PANEL_ON = "ai.saarthi.debug.GUIDANCE_PANEL_ON"
        const val ACTION_PANEL_OFF = "ai.saarthi.debug.GUIDANCE_PANEL_OFF"
    }
}

/** Small top-left overlay listing the last transitions and counters (debug builds only). */
object GuidanceDebugPanel {
    private const val MAX_LINES = 8
    private const val TEXT_SIZE_SP = 10f
    private const val BG = 0xCC000000.toInt()
    private val lines = ArrayDeque<String>()
    private var view: TextView? = null
    private var service: SaarthiAccessibilityService? = null
    private val main = Handler(Looper.getMainLooper())

    fun show(svc: SaarthiAccessibilityService) {
        main.post {
            if (view != null) return@post
            service = svc
            OverlayManager.debugCalibrationEnabled = true
            val tv = TextView(svc).apply {
                setTextColor(Color.WHITE)
                setBackgroundColor(BG)
                textSize = TEXT_SIZE_SP
                setPadding(12, 8, 12, 8)
            }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT,
            ).apply { gravity = Gravity.TOP or Gravity.START }
            runCatching { svc.getSystemService(WindowManager::class.java).addView(tv, params) }
            view = tv
            svc.setDebugGuidanceObserver { line ->
                main.post {
                    lines.addLast(line)
                    while (lines.size > MAX_LINES) lines.removeFirst()
                    val counters = svc.guidanceCountersForDebug().entries.joinToString(" ") { "${it.key}=${it.value}" }
                    view?.text = (lines + "-- $counters").joinToString("\n")
                }
            }
        }
    }

    fun hide() {
        main.post {
            OverlayManager.debugCalibrationEnabled = false
            val svc = service
            svc?.setDebugGuidanceObserver(null)
            view?.let { v -> runCatching { svc?.getSystemService(WindowManager::class.java)?.removeView(v) } }
            view = null
            service = null
            lines.clear()
        }
    }
}
