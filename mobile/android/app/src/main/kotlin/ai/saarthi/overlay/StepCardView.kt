package ai.saarthi.overlay

import android.content.Context
import android.graphics.Color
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
        "ta" -> "✕ முடிந்தது"
        "hi" -> "✕ बंद करें"
        else -> "✕ Done"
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
        else -> "That's okay — let's go back"
    }

    fun targetMissing(lang: String): String = when (normalizeLang(lang)) {
        "ta" -> "பட்டன் தெரியவில்லை — நான் உதவுகிறேன்"
        "hi" -> "बटन दिख नहीं रहा — मैं मदद करता हूँ"
        else -> "I can't see the button — let me help"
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

    fun listening(lang: String): String = when (normalizeLang(lang)) {
        "ta" -> "கேட்கிறேன்… முடிந்ததும் தட்டுங்கள்."
        "hi" -> "सुन रहा हूँ… बोलकर फिर दबाएँ।"
        else -> "Listening… tap again when done."
    }

    fun thinking(lang: String): String = when (normalizeLang(lang)) {
        "ta" -> "ஒரு நிமிடம்…"
        "hi" -> "एक पल…"
        else -> "One moment…"
    }

    fun didntCatch(lang: String): String = when (normalizeLang(lang)) {
        "ta" -> "புரியவில்லை — மீண்டும் சொல்லுங்கள்."
        "hi" -> "समझ नहीं पाया — फिर से बोलें।"
        else -> "I didn't catch that — please try again."
    }

    fun micOff(lang: String): String = when (normalizeLang(lang)) {
        "ta" -> "மைக் அனுமதி இல்லை — தட்டச்சு செய்யவும்."
        "hi" -> "माइक अनुमति बंद है — नीचे लिखें।"
        else -> "Microphone access is off — please type below."
    }

    fun stopped(lang: String): String = when (normalizeLang(lang)) {
        "ta" -> "நிறுத்திவிட்டேன். தொடர மைக்கைத் தட்டுங்கள்."
        "hi" -> "रोक दिया। आगे बढ़ने के लिए माइक दबाएँ।"
        else -> "Stopped. Tap the mic to continue."
    }

    fun resumed(lang: String): String = when (normalizeLang(lang)) {
        "ta" -> "நிறுத்திய இடத்திலிருந்து தொடர்வோம்."
        "hi" -> "जहाँ रुके थे, वहीं से आगे बढ़ते हैं।"
        else -> "Let's continue from where we left off."
    }

    fun circleHint(lang: String): String = when (normalizeLang(lang)) {
        "ta" -> "திரையில் எதைச் சுற்றியும் வரையுங்கள்"
        "hi" -> "स्क्रीन पर किसी भी चीज़ के चारों ओर घेरा बनाएँ"
        else -> "Circle anything on the screen"
    }

    fun circleNeedsVision(lang: String): String = when (normalizeLang(lang)) {
        "ta" -> "இந்தப் பகுதியைப் படிக்க முடியவில்லை — காட்சி உதவி தேவை."
        "hi" -> "यह हिस्सा पढ़ा नहीं जा सका — इसे देखने की ज़रूरत है।"
        else -> "I can see the area, but I need visual understanding for this."
    }

    fun circleNothingFound(lang: String): String = when (normalizeLang(lang)) {
        "ta" -> "அங்கே எந்தப் பொத்தானும் கிடைக்கவில்லை."
        "hi" -> "वहाँ कोई बटन या लिखा हुआ नहीं मिला।"
        else -> "Nothing readable found there. Try circling a button or text."
    }

    fun circleAsk(lang: String): String = when (normalizeLang(lang)) {
        "ta" -> "இதைப் பற்றி மைக்கில் கேளுங்கள்."
        "hi" -> "माइक दबाकर इसके बारे में पूछें।"
        else -> "Tap the mic to ask about this."
    }

    fun circleBlocked(lang: String): String = when (normalizeLang(lang)) {
        "ta" -> "பாதுகாப்பான திரை — இங்கே பகுப்பாய்வு தடைசெய்யப்பட்டுள்ளது."
        "hi" -> "संवेदनशील स्क्रीन — यहाँ विश्लेषण बंद है।"
        else -> "Sensitive screen — circled analysis is blocked here."
    }

    fun wisprUnavailable(lang: String): String = when (normalizeLang(lang)) {
        "ta" -> "Wispr கிடைக்கவில்லை — மீண்டும் முயலவும், Android குரலை முயற்சிக்கவும் அல்லது தட்டச்சு செய்யவும்."
        "hi" -> "Wispr उपलब्ध नहीं है — फिर कोशिश करें, Android वॉइस चुनें या लिखें।"
        else -> "Wispr is unavailable — retry Wispr, try Android voice input, or type."
    }

    fun androidSpeechUnavailable(lang: String): String = when (normalizeLang(lang)) {
        "ta" -> "Android குரல் உள்ளீடு வேலை செய்யவில்லை — மீண்டும் முயலவும் அல்லது தட்டச்சு செய்யவும்."
        "hi" -> "Android वॉइस काम नहीं कर रहा — फिर कोशिश करें या नीचे लिखें।"
        else -> "Android voice input couldn't finish — please retry or type below."
    }
}

/**
 * StepCardView — Top (or auto-flipped bottom) Guided Mode banner card:
 * - Warm cream card matching app_theme.dart (#FDF7F0, 16dp radius, subtle shadow)
 * - Header: Saarthi badge + single-language "Step n of m" + progress dots
 * - Instruction: 20sp bold (max 2 lines), scales cleanly at 1.3x+ font scale
 * - Optional gentle recovery notice pill (off-screen scroll, wrong tap, target missing)
 * - Bottom row: Repeat / Back / Stop buttons (>=48dp height, autosized text)
 */
class StepCardView(
    context: Context,
    private var onRepeat: () -> Unit,
    private var onBack: () -> Unit,
    private var onStop: () -> Unit,
) : LinearLayout(context) {

    private val density = resources.displayMetrics.density
    private var activeLanguage = "en"
    private var lastAnnounced = ""

    private val badgeBg = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.parseColor("#D97736"))
    }

    private val badgeView = TextView(context).apply {
        text = "✦"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        val size = (26 * density).toInt()
        layoutParams = LayoutParams(size, size).apply {
            marginEnd = (8 * density).toInt()
        }
        background = badgeBg
    }

    private val stepLabel = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        setTextColor(Color.parseColor("#8C4A1A"))
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
    }

    private val dotsRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private val captionLabel = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        setTextColor(Color.parseColor("#2B1B10"))
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        setLineSpacing(2f * density, 1.05f)
    }

    private val noticeLabel = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        setTextColor(Color.parseColor("#6B3813"))
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        visibility = View.GONE
        val hPad = (10 * density).toInt()
        val vPad = (6 * density).toInt()
        setPadding(hPad, vPad, hPad, vPad)
        background = GradientDrawable().apply {
            setColor(Color.parseColor("#F5E2D0"))
            cornerRadius = 10f * density
        }
    }

    private lateinit var repeatButton: Button
    private lateinit var backButton: Button
    private lateinit var stopButton: Button
    private var cardTapListener: (() -> Unit)? = null

    init {
        orientation = VERTICAL
        val hPad = (14 * density).toInt()
        val vPad = (12 * density).toInt()
        setPadding(hPad, vPad, hPad, vPad)
        elevation = 10f * density
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        background = GradientDrawable().apply {
            setColor(Color.parseColor("#FDF7F0"))
            cornerRadius = 16f * density
            setStroke((1.5f * density).toInt(), Color.parseColor("#EED9C4"))
        }

        val headerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        headerRow.addView(badgeView)
        headerRow.addView(stepLabel)
        headerRow.addView(dotsRow)
        addView(headerRow)

        captionLabel.setPadding(0, (6 * density).toInt(), 0, (8 * density).toInt())
        addView(captionLabel)

        val noticeParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = (8 * density).toInt()
        }
        addView(noticeLabel, noticeParams)

        val btnRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        repeatButton = makeActionButton("🔊 Repeat", "#F3E4D5", "#6B3813", 0) { onRepeat() }
        backButton = makeActionButton("↩ Back", "#F3E4D5", "#6B3813", (8 * density).toInt()) { onBack() }
        stopButton = makeActionButton("✕ Stop", "#8C4A1A", "#FFFFFF", (8 * density).toInt()) { onStop() }
        btnRow.addView(repeatButton)
        btnRow.addView(backButton)
        btnRow.addView(stopButton)
        addView(btnRow)

        setOnClickListener { cardTapListener?.invoke() }
    }

    private fun makeActionButton(
        label: String,
        bgHex: String,
        fgHex: String,
        startMarginPx: Int,
        onClick: () -> Unit,
    ): Button = Button(context).apply {
        text = label
        contentDescription = label
        isAllCaps = false
        setTextColor(Color.parseColor(fgHex))
        setSingleLine(true)
        ellipsize = TextUtils.TruncateAt.END
        setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1, TypedValue.COMPLEX_UNIT_SP)
        val minH = (48 * density).toInt()
        minHeight = minH
        minimumHeight = minH
        minWidth = 0
        minimumWidth = 0
        val hPad = (6 * density).toInt()
        val vPad = (6 * density).toInt()
        setPadding(hPad, vPad, hPad, vPad)
        layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = startMarginPx
        }
        background = GradientDrawable().apply {
            setColor(Color.parseColor(bgHex))
            cornerRadius = 14f * density
        }
        setOnClickListener { onClick() }
    }

    fun updateCallbacks(
        onRepeat: () -> Unit,
        onBack: () -> Unit,
        onStop: () -> Unit,
        onCardTap: (() -> Unit)? = null,
    ) {
        this.onRepeat = onRepeat
        this.onBack = onBack
        this.onStop = onStop
        this.cardTapListener = onCardTap
        isClickable = onCardTap != null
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

        if (isCompletion) {
            badgeView.text = "✓"
            badgeBg.setColor(Color.parseColor("#2E7D32"))
            stepLabel.text = GuidedStrings.stepOf(activeLanguage, stepTotal.coerceAtLeast(1), stepTotal.coerceAtLeast(1))
            captionLabel.text = captionText
            noticeLabel.visibility = View.GONE
            renderDots(stepTotal, stepTotal)
            repeatButton.visibility = View.GONE
            backButton.visibility = View.GONE
            stopButton.visibility = View.VISIBLE
            stopButton.text = GuidedStrings.doneButton(activeLanguage)
            stopButton.contentDescription = stopButton.text
            announceIfTalkBackChanged(captionText)
            return
        }

        badgeView.text = if (isHold) "🛡" else "✦"
        badgeBg.setColor(Color.parseColor(if (isHold) "#8C4A1A" else "#D97736"))
        stepLabel.text = GuidedStrings.stepOf(activeLanguage, stepIndex, stepTotal)
        captionLabel.text = captionText

        if (!noticeText.isNullOrBlank()) {
            noticeLabel.text = noticeText
            noticeLabel.visibility = View.VISIBLE
        } else {
            noticeLabel.visibility = View.GONE
        }

        renderDots(stepIndex, stepTotal)

        repeatButton.visibility = View.VISIBLE
        repeatButton.text = GuidedStrings.repeatButton(activeLanguage)
        repeatButton.contentDescription = repeatButton.text

        backButton.visibility = View.VISIBLE
        backButton.text = GuidedStrings.backButton(activeLanguage)
        backButton.contentDescription = backButton.text
        val canGoBack = stepIndex > 1 && !isHold
        backButton.isEnabled = canGoBack
        backButton.alpha = if (canGoBack) 1f else 0.45f

        stopButton.visibility = View.VISIBLE
        stopButton.text = GuidedStrings.stopButton(activeLanguage)
        stopButton.contentDescription = stopButton.text

        val speakable = if (!noticeText.isNullOrBlank()) "$captionText. $noticeText" else captionText
        announceIfTalkBackChanged("${stepLabel.text}. $speakable")
    }

    private fun renderDots(stepIndex: Int, stepTotal: Int) {
        dotsRow.removeAllViews()
        val total = stepTotal.coerceIn(1, 8)
        val dotSize = (7 * density).toInt()
        val activeDotWidth = (16 * density).toInt()
        val gap = (4 * density).toInt()
        val clampedActive = stepIndex.coerceIn(1, total)

        for (i in 1..total) {
            val dot = View(context).apply {
                val isCurrent = i == clampedActive
                val isDone = i < clampedActive
                layoutParams = LayoutParams(if (isCurrent) activeDotWidth else dotSize, dotSize).apply {
                    marginStart = if (i == 1) 0 else gap
                }
                background = GradientDrawable().apply {
                    cornerRadius = dotSize / 2f
                    setColor(
                        Color.parseColor(
                            when {
                                isCurrent -> "#D97736"
                                isDone -> "#8C4A1A"
                                else -> "#E8D2BE"
                            }
                        )
                    )
                }
            }
            dotsRow.addView(dot)
        }
    }

    private fun announceIfTalkBackChanged(message: String) {
        if (message == lastAnnounced) return
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        if (am?.isTouchExplorationEnabled == true) {
            lastAnnounced = message
            announceForAccessibility(message)
        } else {
            lastAnnounced = message
        }
    }
}
