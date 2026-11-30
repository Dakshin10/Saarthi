package ai.saarthi.voice

import ai.saarthi.R
import android.annotation.SuppressLint
import android.content.Context
import android.media.MediaPlayer
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * Checks device internet connectivity before recording and plays bundled offline audio clips.
 */
object OfflinePromptPlayer {

    @SuppressLint("MissingPermission")
    fun isOnline(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        return try {
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } catch (_: SecurityException) {
            false
        }
    }

    fun rawResForLanguage(language: String): Int = when (language.lowercase()) {
        "ta", "ta_mixed" -> R.raw.offline_ta
        "hi" -> R.raw.offline_hi
        else -> R.raw.offline_en
    }

    fun playOfflineClip(context: Context, language: String) {
        val resId = rawResForLanguage(language)
        runCatching {
            val mp = MediaPlayer.create(context, resId) ?: return
            mp.setOnCompletionListener { it.release() }
            mp.start()
        }
    }
}
