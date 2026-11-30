package ai.saarthi.launcher

import ai.saarthi.MainActivity
import ai.saarthi.R
import ai.saarthi.device.DeviceApp
import ai.saarthi.device.DeviceContextProvider
import ai.saarthi.overlay.FloatingOverlayService
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.GridView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Opt-in elderly-friendly HOME launcher putting "Ask Saarthi" permanently at the top
 * above a clean 4-column grid of real PackageManager-discovered apps.
 */
class LauncherActivity : Activity() {

    private lateinit var grid: GridView
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_launcher)

        status = findViewById(R.id.launcher_status)
        grid = findViewById(R.id.launcher_grid)

        findViewById<LinearLayout>(R.id.assistant_bar).setOnClickListener {
            FloatingOverlayService.startBubble(this)
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra("open_voice", true)
            }
            startActivity(intent)
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun readSavedLanguage(): String {
        val prefs = getSharedPreferences("FlutterSharedPreferences", MODE_PRIVATE)
        return prefs.getString("flutter.saarthi_language", "en") ?: "en"
    }

    private fun refresh() {
        val lang = readSavedLanguage()
        val barTitle = findViewById<TextView>(R.id.launcher_assistant_label)
        barTitle?.text = when (lang) {
            "ta" -> "சாரதியிடம் கேளுங்கள் — குரல் உதவிக்குத் தட்டுக"
            "hi" -> "सारथी से पूछें — आवाज़ से मदद के लिए दबाएँ"
            else -> getString(R.string.launcher_assistant_hint)
        }

        val snapshot = DeviceContextProvider.snapshot(this)
        val apps = snapshot.apps
            .filter { it.launchable }
            .sortedBy { it.label.lowercase() }

        status.text = when {
            snapshot.discoveryFailed -> getString(R.string.launcher_discovery_failed)
            apps.isEmpty() -> getString(R.string.launcher_no_apps)
            else -> when (lang) {
                "ta" -> "${apps.size} செயலிகள் தயாராக உள்ளன"
                "hi" -> "${apps.size} ऐप तैयार हैं"
                else -> getString(R.string.launcher_app_count, apps.size)
            }
        }
        grid.adapter = AppGridAdapter(apps) { app -> launch(app) }
    }

    private fun launch(app: DeviceApp) {
        val intent = packageManager.getLaunchIntentForPackage(app.packageName)
        if (intent == null) {
            status.text = getString(R.string.launcher_cannot_open, app.label)
            return
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        try {
            startActivity(intent)
        } catch (_: Exception) {
            status.text = getString(R.string.launcher_cannot_open, app.label)
        }
    }

    @Deprecated("Back on a home launcher is intentionally a no-op")
    override fun onBackPressed() {
        // Deliberately empty on HOME surface.
    }
}
