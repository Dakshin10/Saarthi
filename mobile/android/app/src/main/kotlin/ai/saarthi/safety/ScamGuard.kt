package ai.saarthi.safety

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat

/**
 * Scam guard: pauses guidance if a phone call is active while the user opens a
 * payment/banking app or remote-access app (AnyDesk, TeamViewer, QuickSupport, etc.).
 */
object ScamGuard {

    data class ScamAlert(
        val triggered: Boolean,
        val reason: String? = null,
        val speechText: String = "",
        val captionText: String = "",
        val continueLabel: String = "Continue",
        val stopLabel: String = "Stop",
    )

    @SuppressLint("MissingPermission", "HardwareIds")
    fun isCallActive(context: Context): Boolean {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_PHONE_STATE,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) return false

        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager ?: return false
        return try {
            @Suppress("DEPRECATION")
            val state = tm.callState
            state == TelephonyManager.CALL_STATE_OFFHOOK || state == TelephonyManager.CALL_STATE_RINGING
        } catch (_: SecurityException) {
            false
        }
    }

    fun evaluate(
        packageName: String,
        callActive: Boolean,
        language: String = "en",
        paymentPackages: Set<String> = SafetyConfigCache.sensitivePackages,
        remoteAccessPackages: Set<String> = SafetyConfigCache.remoteAccessPackages,
    ): ScamAlert {
        if (!callActive) return ScamAlert(triggered = false)
        val reason = when (packageName) {
            in remoteAccessPackages -> "call_with_remote_access"
            in paymentPackages -> "call_with_payment_app"
            else -> return ScamAlert(triggered = false)
        }
        return ScamAlert(
            triggered = true,
            reason = reason,
            speechText = speechForLanguage(language),
            captionText = captionForLanguage(language),
            continueLabel = when (language.lowercase()) {
                "ta", "ta_mixed" -> "தொடர்"
                "hi" -> "जारी रखें"
                else -> "Continue"
            },
            stopLabel = when (language.lowercase()) {
                "ta", "ta_mixed" -> "நிறுத்து"
                "hi" -> "रोकें"
                else -> "Stop"
            },
        )
    }

    private fun speechForLanguage(language: String): String = when (language.lowercase()) {
        "ta", "ta_mixed" -> "Phone-la yaaravadhu idha seiya solraangala? Bank eppavum PIN kekkaadhu."
        "hi" -> "क्या फ़ोन पर कोई आपसे यह करने को कह रहा है? बैंक कभी आपका पिन नहीं माँगते।"
        else -> "Is someone on the phone asking you to do this? Banks never ask for your PIN."
    }

    private fun captionForLanguage(language: String): String = when (language.lowercase()) {
        "ta", "ta_mixed" -> "வங்கி ஒருபோதும் PIN கேட்காது. கவனமாக இருங்கள்."
        "hi" -> "बैंक कभी आपका PIN नहीं माँगते। सावधान रहें।"
        else -> "Banks never ask for your PIN."
    }
}
