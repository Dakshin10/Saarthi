package ai.saarthi.crawl

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Debug-only BroadcastReceiver triggered strictly via `adb shell am broadcast`.
 * Registered only in src/debug/AndroidManifest.xml so release builds exclude crawl mode completely.
 */
class CrawlBroadcastReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_START_CRAWL = "ai.saarthi.debug.ACTION_START_CRAWL"
        const val ACTION_STOP_CRAWL = "ai.saarthi.debug.ACTION_STOP_CRAWL"
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_START_CRAWL -> {
                val pkg = intent.getStringExtra("package") ?: "com.android.settings"
                val displayName = intent.getStringExtra("display_name")
                    ?: pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() }
                val versionRange = intent.getStringExtra("version_range") ?: "*"
                val oem = intent.getStringExtra("oem") ?: "aosp"
                val systemLang = intent.getStringExtra("system_lang") ?: "en"
                val maxDepth = intent.getIntExtra("max_depth", 6)
                val maxScreens = intent.getIntExtra("max_screens", 300)
                val settleDelayMs = intent.getLongExtra("settle_delay_ms", 600L)

                val started = ScreenCrawler.start(
                    CrawlConfig(
                        packageName = pkg,
                        displayName = displayName,
                        versionRange = versionRange,
                        oem = oem,
                        systemLang = systemLang,
                        maxDepth = maxDepth,
                        maxScreens = maxScreens,
                        settleDelayMs = settleDelayMs,
                    )
                )
                Log.i("SaarthiCrawl", "ACTION_START_CRAWL pkg=$pkg oem=$oem started=$started")
            }
            ACTION_STOP_CRAWL -> {
                ScreenCrawler.stop()
                Log.i("SaarthiCrawl", "ACTION_STOP_CRAWL stopped")
            }
        }
    }
}
