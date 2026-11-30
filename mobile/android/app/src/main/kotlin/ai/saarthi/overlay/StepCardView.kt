package ai.saarthi.overlay

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale

/**
 * Single-language string catalogue shared across native Android Guided Mode overlays & TTS.
 * Never mixes multiple languages on screen at once.
 */
object GuidedStrings {
    fun normalizeLang(language: String?): String = when {
        language == null -> "en"
        language.startsWith("ta", ignoreCase = true) -> "ta"
        language.startsWith("hi", ignoreCase = true) -> "hi"
        else -> "en"
    }

    fun localeFor(language: String): Locale = when (normalizeLang(language)) {
        "ta" -> Locale("ta", "IN")
        "hi" -> Locale("hi", "IN")
        else -> Locale("en", "IN")
    }

    fun stepOf(lang: String, index: Int, total: Int): String = when (normalizeLang(lang)) {
        "ta" -> "படி $index / $total"
        "hi" -> "चरण $index / $total"
        else -> "Step $index of $total"
    }

    fun languageDisplayName(lang: String): String = when (normalizeLang(lang)) {
        "ta" -> "தமிழ்"
        "hi" -> "हिन्दी"
        else -> "English"
    }

    fun guidingStatus(lang: String, index: Int, total: Int): String = when (normalizeLang(lang)) {
        "ta" -> "வழிகாட்டுகிறது · $index/$total"
        "hi" -> "मार्गदर्शन · $index/$total"
        else -> "Guiding you · $index/$total"
    }

    fun speakingStatus(lang: String): String = when (normalizeLang(lang)) {
        "ta" -> "பேசுகிறது…"
        "hi" -> "बोल रहा है…"
        else -> "Speaking…"
    }

    fun nextButton(lang: String): String = when (normalizeLang(lang)) {
        "ta" -> "அடுத்து ▸"
        "hi" -> "आगे ▸"
        else -> "Next ▸"
    }

    fun repeatButton(lang: String): String = when (normalizeLang(lang)) {
        "ta" -> "🔊 மீண்டும்"
        "hi" -> "🔊 दोहराएँ"
        else -> "🔊 Repeat"
    }

    fun backButton(lang: String): String = when (normalizeLang(lang)) {
        "ta" -> "↩ பின்னால்"
        "hi" -> "↩ वापस"
        else -> "↩ Back"
    }

    fun stopButton(lang: String): String = when (normalizeLang(lang)) {
        "ta" -> "✕ நிறுத்து"
        "hi" -> "✕ रोकें"
        else -> "✕ Stop"
    }

    fun doneButton(lang: String): String = when (normalizeLang(lang)) {
        "ta" -> "✓ முடிந்தது"
        "hi" -> "✓ हो गया"
        else -> "✓ Done"
    }

    fun tapCallout(lang: String, label: String): String = when (normalizeLang(lang)) {
        "ta" -> "தட்டுக: $label"
        "hi" -> "दबाएँ: $label"
        else -> "Tap: $label"
    }

    fun scrollDown(lang: String): String = when (normalizeLang(lang)) {
        "ta" -> "சற்று கீழே உருட்டவும்"
        "hi" -> "थोड़ा नीचे स्क्रॉल करें"
        else -> "Scroll down a little"
    }

    fun scrollUp(lang: String): String = when (normalizeLang(lang)) {
        "ta" -> "சற்று மேலே உருட்டவும்"
        "hi" -> "थोड़ा ऊपर स्क्रॉल करें"
        else -> "Scroll up a little"
    }

    fun wrongTap(lang: String): String = when (normalizeLang(lang)) {
        "ta" -> "பரவாயில்லை — மீண்டும் செல்வோம்"
        "hi" -> "कोई बात नहीं — वापस चलते हैं"
        else -> "That's okay — let's try again"
    }

    fun targetMissing(lang: String): String = when (normalizeLang(lang)) {
        "ta" -> "பட்டன் தெரியவில்லை — நான் உதவுகிறேன்"
        "hi" -> "बटन दिख नहीं रहा — मैं मदद करता हूँ"
        else -> "Searching for button on screen…"
    }

    fun sensitiveHold(lang: String): String = when (normalizeLang(lang)) {
        "ta" -> "பாதுகாப்பான திரை — இதை நீங்களே செய்யுங்கள்."
        "hi" -> "संवेदनशील स्क्रीन — कृपया इसे स्वयं पूरा करें।"
        else -> "Sensitive screen — please complete this step yourself."
    }

    fun defaultDone(lang: String): String = when (normalizeLang(lang)) {
        "ta" -> "முடிந்தது! பணி நிறைவடைந்தது."
        "hi" -> "हो गया! कार्य पूरा हुआ।"
        else -> "Done! Task completed."
    }

    fun wrongSubScreen(lang: String, header: String?): String {
        val clean = header?.trim()?.takeIf { it.isNotEmpty() }
        return when (normalizeLang(lang)) {
            "ta" -> if (clean != null) {
                "நீங்கள் '$clean' திரையில் உள்ளீர்கள். திரும்பிச் செல்ல மேலே உள்ள Back (←) பொத்தானைத் தட்டவும்."
            } else {
                "வேறு திரையில் உள்ளீர்கள். திரும்பிச் செல்ல Back (←) பொத்தானைத் தட்டவும்."
            }
            "hi" -> if (clean != null) {
                "आप '$clean' स्क्रीन पर हैं। वापस जाने के लिए ऊपर बाएँ Back (←) दबाएँ।"
            } else {
                "आप दूसरी स्क्रीन पर हैं। वापस जाने के लिए Back (←) दबाएँ।"
            }
            else -> if (clean != null) {
                "You're on '$clean'. Tap the Back arrow (←) to return."
            } else {
                "You're on a different screen. Tap the Back arrow (←) to return."
            }
        }
    }

    fun leftTargetApp(lang: String, appName: String): String = when (normalizeLang(lang)) {
        "ta" -> "$appName-ஐ விட்டு வெளியேறிவிட்டீர்கள். மீண்டும் திறக்க கீழே தட்டவும்."
        "hi" -> "आप $appName से बाहर आ गए हैं। वापस जाने के लिए नीचे दबाएँ।"
        else -> "You left $appName. Tap below to return to $appName."
    }

    fun unexpectedDialog(lang: String, dismissLabel: String): String = when (normalizeLang(lang)) {
        "ta" -> "பாப்-அப் வந்துள்ளது. அதை மூட '$dismissLabel'-ஐத் தட்டவும்."
        "hi" -> "पॉप-अप आया है। इसे बंद करने के लिए '$dismissLabel' दबाएँ।"
        else -> "Popup appeared. Tap '$dismissLabel' to close it."
    }

    fun backtrackedNotice(lang: String, stepCaption: String): String = when (normalizeLang(lang)) {
        "ta" -> "முந்தைய திரைக்குத் திரும்பியுள்ளோம்: $stepCaption"
        "hi" -> "पिछली स्क्रीन पर वापस आ गए: $stepCaption"
        else -> "Back on previous screen — let's do: $stepCaption"
    }

    /**
     * Guidance Engine v2 messages ([GuidanceSessionController.Msg]) in en / ta / hi.
     * [arg] carries the recipe's disabled-hint text or a spoken position cue.
     */
    fun forMsg(lang: String, msg: ai.saarthi.session.GuidanceSessionController.Msg, arg: String? = null): String {
        val l = normalizeLang(lang)
        fun t(en: String, ta: String, hi: String) = when (l) { "ta" -> ta; "hi" -> hi; else -> en }
        return when (msg) {
            ai.saarthi.session.GuidanceSessionController.Msg.LOADING_WAIT -> t(
                "Please wait a moment, it's loading.", "சற்று காத்திருங்கள், ஏற்றப்படுகிறது.", "कृपया थोड़ा रुकिए, लोड हो रहा है।")
            ai.saarthi.session.GuidanceSessionController.Msg.DIFFERENT_BUTTON -> t(
                "That's a different button. The one we need is in the yellow box.",
                "அது வேறு பொத்தான். நமக்கு வேண்டியது மஞ்சள் பெட்டியில் உள்ளது.",
                "वह दूसरा बटन है। हमें जो चाहिए वह पीले बॉक्स में है।")
            ai.saarthi.session.GuidanceSessionController.Msg.DIFFERENT_SWITCH -> t(
                "That's a different switch. Please use the one in the yellow box.",
                "அது வேறு சுவிட்ச். மஞ்சள் பெட்டியில் உள்ளதைப் பயன்படுத்துங்கள்.",
                "वह दूसरा स्विच है। कृपया पीले बॉक्स वाला स्विच इस्तेमाल करें।")
            ai.saarthi.session.GuidanceSessionController.Msg.TAP_INSIDE_BOX -> t(
                "Tap inside the yellow box.", "மஞ்சள் பெட்டிக்குள் தட்டவும்.", "पीले बॉक्स के अंदर दबाएँ।")
            ai.saarthi.session.GuidanceSessionController.Msg.UNEXPECTED_DIALOG -> t(
                "A message popped up. Let's close it: tap the button in the yellow box.",
                "ஒரு செய்தி தோன்றியது. அதை மூடுவோம்: மஞ்சள் பெட்டியில் உள்ள பொத்தானைத் தட்டவும்.",
                "एक संदेश आ गया। इसे बंद करते हैं: पीले बॉक्स वाला बटन दबाएँ।")
            ai.saarthi.session.GuidanceSessionController.Msg.TAP_OUTSIDE -> t(
                "Let's close this. Tap outside the box, in the shaded area.",
                "இதை மூடுவோம். பெட்டிக்கு வெளியே, நிழலான பகுதியில் தட்டவும்.",
                "इसे बंद करते हैं। बॉक्स के बाहर, धुंधले हिस्से पर दबाएँ।")
            ai.saarthi.session.GuidanceSessionController.Msg.OFF_APP_PAUSED -> t(
                "I've paused the guide. Tap the Saarthi button when you want to continue.",
                "வழிகாட்டியை நிறுத்தி வைத்துள்ளேன். தொடர Saarthi பொத்தானைத் தட்டவும்.",
                "मैंने गाइड रोक दी है। जारी रखने के लिए Saarthi बटन दबाएँ।")
            ai.saarthi.session.GuidanceSessionController.Msg.RESUMED -> t(
                "Welcome back. Let's continue.", "மீண்டும் வருக. தொடருவோம்.", "वापसी पर स्वागत है। चलिए जारी रखें।")
            ai.saarthi.session.GuidanceSessionController.Msg.KEYBOARD_HINT -> t(
                "The keyboard opened. You can close it with the Back button or by swiping back.",
                "விசைப்பலகை திறந்தது. Back பொத்தான் அல்லது பின் ஸ்வைப் மூலம் மூடலாம்.",
                "कीबोर्ड खुल गया। आप इसे Back बटन से या पीछे स्वाइप करके बंद कर सकते हैं।")
            ai.saarthi.session.GuidanceSessionController.Msg.SCROLL_DOWN -> scrollDown(l)
            ai.saarthi.session.GuidanceSessionController.Msg.SCROLL_UP -> scrollUp(l)
            ai.saarthi.session.GuidanceSessionController.Msg.SCROLL_BACK -> t(
                "You went a little too far. Scroll back a little.",
                "கொஞ்சம் அதிகமாகச் சென்றுவிட்டீர்கள். சற்று பின்னோக்கி ஸ்க்ரோல் செய்யுங்கள்.",
                "आप थोड़ा आगे निकल गए। थोड़ा वापस स्क्रॉल करें।")
            ai.saarthi.session.GuidanceSessionController.Msg.DISABLED_TARGET -> arg?.takeIf { it.isNotBlank() } ?: t(
                "This button is not ready yet. Something else needs to be done first.",
                "இந்த பொத்தான் இன்னும் தயாராக இல்லை. முதலில் வேறொன்றைச் செய்ய வேண்டும்.",
                "यह बटन अभी तैयार नहीं है। पहले कुछ और करना होगा।")
            ai.saarthi.session.GuidanceSessionController.Msg.POSITION_CUE -> t(
                "It's ${arg.orEmpty()}.", "அது ${arg.orEmpty()} உள்ளது.", "यह ${arg.orEmpty()} है।")
            ai.saarthi.session.GuidanceSessionController.Msg.IDLE_REPEAT -> t(
                "Take your time. Tap inside the yellow box when you are ready.",
                "நேரம் எடுத்துக்கொள்ளுங்கள். தயாரானதும் மஞ்சள் பெட்டிக்குள் தட்டவும்.",
                "आराम से कीजिए। तैयार होने पर पीले बॉक्स के अंदर दबाएँ।")
            ai.saarthi.session.GuidanceSessionController.Msg.EXPLAIN_AGAIN -> t(
                "Shall I explain again? Tap Repeat.", "மீண்டும் விளக்கட்டுமா? Repeat-ஐத் தட்டவும்.", "क्या मैं फिर से समझाऊँ? Repeat दबाएँ।")
            ai.saarthi.session.GuidanceSessionController.Msg.RESTART_OFFER -> t(
                "Shall we start again from the beginning?", "தொடக்கத்திலிருந்து மீண்டும் தொடங்கலாமா?", "क्या शुरुआत से फिर से करें?")
            ai.saarthi.session.GuidanceSessionController.Msg.CANT_FIND -> t(
                "I can't find it on this screen. Let's start again from the beginning.",
                "இந்தத் திரையில் அதைக் காணவில்லை. தொடக்கத்திலிருந்து மீண்டும் தொடங்குவோம்.",
                "मुझे यह इस स्क्रीन पर नहीं मिल रहा। चलिए शुरुआत से फिर करते हैं।")
            ai.saarthi.session.GuidanceSessionController.Msg.REROUTE -> t(
                "No problem, we can get there from here too.", "பரவாயில்லை, இங்கிருந்தும் அங்கே செல்லலாம்.", "कोई बात नहीं, यहाँ से भी वहाँ पहुँच सकते हैं।")
            ai.saarthi.session.GuidanceSessionController.Msg.WRONG_SCREEN_BACK -> t(
                "This is a different screen. Tap Back in the yellow box to return.",
                "இது வேறு திரை. திரும்ப மஞ்சள் பெட்டியில் உள்ள Back-ஐத் தட்டவும்.",
                "यह दूसरी स्क्रीन है। वापस जाने के लिए पीले बॉक्स में Back दबाएँ।")
            ai.saarthi.session.GuidanceSessionController.Msg.GESTURE_BACK -> t(
                "This is a different screen. To go back, swipe in from the left edge of the screen, like the arrow shows.",
                "இது வேறு திரை. பின் செல்ல, அம்புக்குறி காட்டுவது போல திரையின் இடது ஓரத்திலிருந்து உள்ளே ஸ்வைப் செய்யுங்கள்.",
                "यह दूसरी स्क्रीन है। वापस जाने के लिए तीर की तरह स्क्रीन के बाएँ किनारे से अंदर स्वाइप करें।")
            ai.saarthi.session.GuidanceSessionController.Msg.INTERSTITIAL -> t(
                "The app is showing a welcome or update screen. Please finish it, then I'll continue.",
                "செயலி வரவேற்பு அல்லது புதுப்பிப்புத் திரையைக் காட்டுகிறது. அதை முடித்ததும் நான் தொடர்கிறேன்.",
                "ऐप स्वागत या अपडेट स्क्रीन दिखा रहा है। इसे पूरा कर लें, फिर मैं जारी रखूँगा।")
            ai.saarthi.session.GuidanceSessionController.Msg.SLOW_MODE -> t(
                "Let's go slowly, one thing at a time.", "மெதுவாக, ஒவ்வொன்றாகச் செய்வோம்.", "धीरे-धीरे, एक-एक करके करते हैं।")
            ai.saarthi.session.GuidanceSessionController.Msg.OVERFLOW_MENU -> t(
                "It may be in the menu. Tap the three dots at the top right.",
                "அது மெனுவில் இருக்கலாம். மேல் வலதில் உள்ள மூன்று புள்ளிகளைத் தட்டவும்.",
                "यह मेनू में हो सकता है। ऊपर दाईं ओर तीन बिंदु दबाएँ।")
            ai.saarthi.session.GuidanceSessionController.Msg.APP_NOT_INSTALLED -> t(
                "This app is not installed on your phone. I have opened the Play Store so you can install it first.",
                "இந்தச் செயலி உங்கள் ஃபோனில் இல்லை. முதலில் நிறுவ Play Store-ஐத் திறந்துள்ளேன்.",
                "यह ऐप आपके फ़ोन में नहीं है। पहले इंस्टॉल करने के लिए मैंने Play Store खोल दिया है।")
            ai.saarthi.session.GuidanceSessionController.Msg.APP_VERSION_UNSUPPORTED -> t(
                "Your version of this app (${arg.orEmpty()}) is different from the one I know. Please update the app, then ask me again.",
                "உங்கள் செயலியின் பதிப்பு (${arg.orEmpty()}) எனக்குத் தெரிந்ததிலிருந்து வேறுபட்டது. செயலியைப் புதுப்பித்து மீண்டும் கேளுங்கள்.",
                "आपके ऐप का संस्करण (${arg.orEmpty()}) मेरी जानकारी वाले से अलग है। कृपया ऐप अपडेट करके फिर पूछें।")
        }
    }

    fun restartChip(lang: String): String = when (normalizeLang(lang)) {
        "ta" -> "மீண்டும் தொடங்கு"
        "hi" -> "फिर से शुरू करें"
        else -> "Start again"
    }

    fun continueChip(lang: String): String = when (normalizeLang(lang)) {
        "ta" -> "தொடர்க"
        "hi" -> "जारी रखें"
        else -> "Continue"
    }

    /**
     * Spoken when the user taps the "Go Back" chip. Saarthi is guide-only, so it explains
     * how to go back instead of pressing Back itself.
     */
    fun pressBackHint(lang: String, hasVisibleBack: Boolean): String = when (normalizeLang(lang)) {
        "ta" -> if (hasVisibleBack) {
            "மஞ்சள் பெட்டியில் உள்ள Back (←) பொத்தானைத் தட்டவும்."
        } else {
            "உங்கள் ஃபோனின் Back பொத்தானை அழுத்தவும், அல்லது திரையின் இடது ஓரத்திலிருந்து உள்ளே ஸ்வைப் செய்யவும்."
        }
        "hi" -> if (hasVisibleBack) {
            "पीले बॉक्स में दिखे Back (←) बटन को दबाएँ।"
        } else {
            "अपने फ़ोन का Back बटन दबाएँ, या स्क्रीन के बाएँ किनारे से अंदर की ओर स्वाइप करें।"
        }
        else -> if (hasVisibleBack) {
            "Tap the Back (←) button in the yellow box."
        } else {
            "Press your phone's Back button, or swipe in from the left edge of the screen."
        }
    }

    fun goBackChip(lang: String): String = when (normalizeLang(lang)) {
        "ta" -> "← பின்செல்"
        "hi" -> "← वापस जाएँ"
        else -> "← Go Back"
    }

    fun returnToAppChip(lang: String, appName: String): String = when (normalizeLang(lang)) {
        "ta" -> "$appName திற"
        "hi" -> "$appName खोलें"
        else -> "Open $appName"
    }
}

/**
 * StepCardView — Compact floating Guided Mode bar styled identically to Saarthi's Flutter palette:
 * - Warm Cream surface (SaarthiOverlayTheme.CARD_WARM_SURFACE) + PeachBorder stroke
 * - Crisp Espresso InkDark caption + AmberGlow->Terracotta voice/repeat orb
 * - Prominent Terracotta "Next ▸" pill button + compact PeachSoft Back + muted Stop square
 * - Live status dot ("Speaking…" / "Guiding you · n/m") + language pill + flip "⇅"
 */
class StepCardView(
    context: Context,
    private var onRepeat: () -> Unit,
    private var onBack: () -> Unit,
    private var onStop: () -> Unit,
    private var onNext: (() -> Unit)? = null,
) : LinearLayout(context) {

    private val density = resources.displayMetrics.density
    private var activeLanguage = "en"
    private var currentStepIdx = 1
    private var currentStepTotal = 1
    private var isHoldState = false
    private var isCompletionState = false
    private var currentVoiceState: AssistantUiState = AssistantUiState.GUIDING
    private var lastAnnounced = ""

    private val statusDotBg = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(SaarthiOverlayTheme.STATUS_SUCCESS)
    }

    private val statusDotView = View(context).apply {
        val size = (8 * density).toInt()
        layoutParams = LayoutParams(size, size).apply {
            marginEnd = (6 * density).toInt()
        }
        background = statusDotBg
    }

    private val statusLabel = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        setTextColor(SaarthiOverlayTheme.INK_MUTED)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
    }

    private val langBadge = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        setTextColor(SaarthiOverlayTheme.TERRACOTTA)
        val hPad = (8 * density).toInt()
        val vPad = (3 * density).toInt()
        setPadding(hPad, vPad, hPad, vPad)
        background = GradientDrawable().apply {
            setColor(SaarthiOverlayTheme.PEACH_SOFT)
            cornerRadius = 8f * density
        }
        layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = (6 * density).toInt()
        }
    }

    private var onFlipPosition: (() -> Unit)? = null

    private val moveCardButton = TextView(context).apply {
        text = "⇅"
        contentDescription = "Move card"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        setTextColor(SaarthiOverlayTheme.TERRACOTTA)
        gravity = Gravity.CENTER
        val w = (28 * density).toInt()
        val h = (24 * density).toInt()
        layoutParams = LayoutParams(w, h).apply {
            marginStart = (6 * density).toInt()
        }
        background = GradientDrawable().apply {
            setColor(SaarthiOverlayTheme.PEACH_SOFT)
            cornerRadius = 8f * density
        }
        setOnClickListener { onFlipPosition?.invoke() }
    }

    private val captionLabel = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        setTextColor(SaarthiOverlayTheme.INK_DARK)
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        setLineSpacing(2f * density, 1.05f)
    }

    private val noticeLabel = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        setTextColor(SaarthiOverlayTheme.NOTICE_INK)
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        visibility = View.GONE
        val hPad = (10 * density).toInt()
        val vPad = (5 * density).toInt()
        setPadding(hPad, vPad, hPad, vPad)
        background = GradientDrawable().apply {
            setColor(SaarthiOverlayTheme.NOTICE_BG)
            cornerRadius = 10f * density
            setStroke((1f * density).toInt(), SaarthiOverlayTheme.PEACH_BORDER)
        }
    }

    private val orbRepeatButton: TextView
    private val backButton: Button
    private val nextButton: Button
    private val stopButton: Button
    private var cardTapListener: (() -> Unit)? = null

    private val optionsRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = View.GONE
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = (8 * density).toInt()
        }
    }

    private val waveformView = VoiceWaveformView(context).apply {
        visibility = View.GONE
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, (24 * density).toInt()).apply {
            bottomMargin = (8 * density).toInt()
        }
    }

    init {
        orientation = VERTICAL
        val hPad = (14 * density).toInt()
        val vPad = (12 * density).toInt()
        setPadding(hPad, vPad, hPad, vPad)
        elevation = 14f * density
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        background = GradientDrawable().apply {
            setColor(SaarthiOverlayTheme.CARD_WARM_SURFACE)
            cornerRadius = 20f * density
            setStroke((1.5f * density).toInt(), SaarthiOverlayTheme.PEACH_BORDER)
        }

        captionLabel.setPadding(0, 0, 0, (10 * density).toInt())
        addView(captionLabel)

        val noticeParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = (8 * density).toInt()
        }
        addView(noticeLabel, noticeParams)
        addView(waveformView)
        addView(optionsRow)

        val btnRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }

        val orbSize = (44 * density).toInt()
        orbRepeatButton = TextView(context).apply {
            text = "✦"
            contentDescription = "Repeat instruction"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            setTextColor(SaarthiOverlayTheme.WHITE)
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(orbSize, orbSize).apply {
                marginEnd = (8 * density).toInt()
            }
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(SaarthiOverlayTheme.AMBER_GLOW, SaarthiOverlayTheme.TERRACOTTA),
            ).apply {
                shape = GradientDrawable.OVAL
                setStroke((1.5f * density).toInt(), SaarthiOverlayTheme.HIGHLIGHT_GOLD)
            }
            setOnClickListener { onRepeat() }
        }

        backButton = makeActionButton(
            "↩",
            SaarthiOverlayTheme.PEACH_SOFT,
            SaarthiOverlayTheme.TERRACOTTA,
            0,
            weight = 0f,
            fixedWidthPx = (40 * density).toInt(),
        ) {
            onBack()
        }.apply {
            (layoutParams as LayoutParams).marginEnd = (8 * density).toInt()
        }

        nextButton = makeActionButton(
            "Next ▸",
            SaarthiOverlayTheme.TERRACOTTA,
            SaarthiOverlayTheme.WHITE,
            0,
            weight = 1f,
        ) {
            onNext?.invoke() ?: onRepeat()
        }

        stopButton = makeActionButton(
            "■",
            SaarthiOverlayTheme.STOP_SURFACE,
            SaarthiOverlayTheme.STOP_INK,
            (8 * density).toInt(),
            weight = 0f,
            fixedWidthPx = orbSize,
        ) {
            onStop()
        }

        btnRow.addView(orbRepeatButton)
        btnRow.addView(backButton)
        btnRow.addView(nextButton)
        btnRow.addView(stopButton)
        addView(btnRow)

        val footerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = (9 * density).toInt()
            }
        }
        footerRow.addView(statusDotView)
        footerRow.addView(statusLabel)
        footerRow.addView(langBadge)
        footerRow.addView(moveCardButton)
        addView(footerRow)

        setOnClickListener { cardTapListener?.invoke() }
    }

    private fun makeActionButton(
        label: String,
        bgColor: Int,
        fgColor: Int,
        startMarginPx: Int,
        weight: Float,
        fixedWidthPx: Int = 0,
        onClick: () -> Unit,
    ): Button = Button(context).apply {
        text = label
        contentDescription = label
        isAllCaps = false
        setTextColor(fgColor)
        setSingleLine(true)
        ellipsize = TextUtils.TruncateAt.END
        setAutoSizeTextTypeUniformWithConfiguration(11, 15, 1, TypedValue.COMPLEX_UNIT_SP)
        val btnH = (44 * density).toInt()
        minHeight = btnH
        minimumHeight = btnH
        minWidth = 0
        minimumWidth = 0
        val hPad = (8 * density).toInt()
        val vPad = (4 * density).toInt()
        setPadding(hPad, vPad, hPad, vPad)
        layoutParams = if (weight > 0f) {
            LayoutParams(0, btnH, weight)
        } else {
            LayoutParams(fixedWidthPx.coerceAtLeast(btnH), btnH)
        }.apply {
            marginStart = startMarginPx
        }
        background = GradientDrawable().apply {
            setColor(bgColor)
            cornerRadius = 14f * density
        }
        setOnClickListener { onClick() }
    }

    fun updateCallbacks(
        onRepeat: () -> Unit,
        onBack: () -> Unit,
        onStop: () -> Unit,
        onNext: (() -> Unit)? = null,
        onCardTap: (() -> Unit)? = null,
        onFlipCard: (() -> Unit)? = null,
    ) {
        this.onRepeat = onRepeat
        this.onBack = onBack
        this.onStop = onStop
        this.onNext = onNext
        this.cardTapListener = onCardTap
        this.onFlipPosition = onFlipCard
        moveCardButton.visibility = if (onFlipCard != null) View.VISIBLE else View.GONE
        isClickable = onCardTap != null
    }

    fun setVoiceUiState(state: AssistantUiState, rmsLevel: Float = 0f) {
        currentVoiceState = state
        refreshFooterStatus()
        if (!state.showsWaveform || state == AssistantUiState.SPEAKING) {
            waveformView.setMode(VoiceWaveformView.Mode.IDLE)
            waveformView.visibility = View.GONE
            return
        }
        waveformView.visibility = View.VISIBLE
        val mode = when (state) {
            AssistantUiState.LISTENING -> VoiceWaveformView.Mode.LISTENING
            AssistantUiState.THINKING -> VoiceWaveformView.Mode.THINKING
            AssistantUiState.SPEAKING -> VoiceWaveformView.Mode.SPEAKING
            else -> VoiceWaveformView.Mode.IDLE
        }
        waveformView.setMode(mode)
        waveformView.setLevel(rmsLevel)
    }

    fun bindOptions(options: List<String>, onSelect: ((String) -> Unit)?) {
        optionsRow.removeAllViews()
        val trimmed = options.map { it.trim() }.filter { it.isNotEmpty() }.take(3)
        if (trimmed.isEmpty() || onSelect == null) {
            optionsRow.visibility = View.GONE
            return
        }
        optionsRow.visibility = View.VISIBLE
        trimmed.forEachIndexed { idx, label ->
            val margin = if (idx == 0) 0 else (8 * density).toInt()
            val btn = makeActionButton(
                label,
                SaarthiOverlayTheme.HIGHLIGHT_GOLD,
                SaarthiOverlayTheme.INK_DARK,
                margin,
                weight = 1f,
            ) {
                onSelect(label)
            }
            optionsRow.addView(btn)
        }
    }

    fun bind(
        stepIndex: Int,
        stepTotal: Int,
        captionText: String,
        language: String = activeLanguage,
        noticeText: String? = null,
        isHold: Boolean = false,
        isCompletion: Boolean = false,
    ) {
        activeLanguage = GuidedStrings.normalizeLang(language)
        currentStepIdx = stepIndex.coerceAtLeast(1)
        currentStepTotal = stepTotal.coerceAtLeast(1)
        isHoldState = isHold
        isCompletionState = isCompletion

        langBadge.text = GuidedStrings.languageDisplayName(activeLanguage)
        captionLabel.text = captionText

        if (isCompletion) {
            noticeLabel.visibility = View.GONE
            orbRepeatButton.visibility = View.GONE
            backButton.visibility = View.GONE
            nextButton.visibility = View.GONE
            stopButton.visibility = View.VISIBLE
            stopButton.text = "✓"
            stopButton.setTextColor(SaarthiOverlayTheme.WHITE)
            stopButton.contentDescription = GuidedStrings.doneButton(activeLanguage)
            (stopButton.background as? GradientDrawable)?.setColor(SaarthiOverlayTheme.STATUS_SUCCESS)
            refreshFooterStatus()
            announceIfTalkBackChanged(captionText)
            return
        }

        if (!noticeText.isNullOrBlank()) {
            noticeLabel.text = noticeText
            noticeLabel.visibility = View.VISIBLE
        } else {
            noticeLabel.visibility = View.GONE
        }

        orbRepeatButton.visibility = View.VISIBLE
        orbRepeatButton.contentDescription = GuidedStrings.repeatButton(activeLanguage)

        val canGoBack = stepIndex > 1 && !isHold
        backButton.visibility = if (canGoBack) View.VISIBLE else View.GONE
        backButton.isEnabled = canGoBack
        backButton.contentDescription = GuidedStrings.backButton(activeLanguage)

        val hasNextHandler = onNext != null && !isHold
        nextButton.visibility = View.VISIBLE
        nextButton.isEnabled = hasNextHandler
        nextButton.alpha = if (hasNextHandler) 1f else 0.55f
        nextButton.text = if (stepIndex >= stepTotal) {
            GuidedStrings.doneButton(activeLanguage)
        } else {
            GuidedStrings.nextButton(activeLanguage)
        }
        nextButton.contentDescription = nextButton.text

        stopButton.visibility = View.VISIBLE
        stopButton.text = "■"
        stopButton.setTextColor(SaarthiOverlayTheme.STOP_INK)
        stopButton.contentDescription = GuidedStrings.stopButton(activeLanguage)
        (stopButton.background as? GradientDrawable)?.setColor(SaarthiOverlayTheme.STOP_SURFACE)

        refreshFooterStatus()

        val speakable = if (!noticeText.isNullOrBlank()) "$captionText. $noticeText" else captionText
        val stepPrefix = GuidedStrings.stepOf(activeLanguage, currentStepIdx, currentStepTotal)
        announceIfTalkBackChanged("$stepPrefix. $speakable")
    }

    private fun refreshFooterStatus() {
        when {
            isCompletionState -> {
                statusDotBg.setColor(SaarthiOverlayTheme.STATUS_SUCCESS)
                statusLabel.text = GuidedStrings.doneButton(activeLanguage)
            }
            isHoldState -> {
                statusDotBg.setColor(SaarthiOverlayTheme.STATUS_HOLD)
                statusLabel.text = GuidedStrings.stepOf(activeLanguage, currentStepIdx, currentStepTotal)
            }
            currentVoiceState == AssistantUiState.SPEAKING -> {
                statusDotBg.setColor(SaarthiOverlayTheme.STATUS_SPEAKING)
                statusLabel.text = "${GuidedStrings.speakingStatus(activeLanguage)} · $currentStepIdx/$currentStepTotal"
            }
            else -> {
                statusDotBg.setColor(SaarthiOverlayTheme.STATUS_SUCCESS)
                statusLabel.text = GuidedStrings.guidingStatus(activeLanguage, currentStepIdx, currentStepTotal)
            }
        }
    }

    private fun announceIfTalkBackChanged(announcement: String) {
        if (announcement == lastAnnounced) return
        lastAnnounced = announcement
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        if (am?.isEnabled == true && am.isTouchExplorationEnabled) {
            @Suppress("DEPRECATION")
            announceForAccessibility(announcement)
        }
    }
}
