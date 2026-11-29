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
}

/**
 * StepCardView — Sleek compact floating dark navigation bar:
 * - Floating dark pill (#1E1F22, 20dp radius, subtle border) positioned cleanly at the bottom
 * - Instruction header (15.5sp crisp white, max 2 lines)
 * - Control strip: Circular orb button (repeat voice), Back button, prominent "Next ▸", Stop "■"
 * - Footer: live emerald status dot ("Speaking…" / "Guiding you · n/m") + active language pill + flip "⇅"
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
        setColor(Color.parseColor("#00E676"))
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
        setTextColor(Color.parseColor("#E8EAEF"))
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
    }

    private val langBadge = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        setTextColor(Color.parseColor("#B0B5C0"))
        val hPad = (8 * density).toInt()
        val vPad = (3 * density).toInt()
        setPadding(hPad, vPad, hPad, vPad)
        background = GradientDrawable().apply {
            setColor(Color.parseColor("#2B2D32"))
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
        setTextColor(Color.parseColor("#C2C6D0"))
        gravity = Gravity.CENTER
        val w = (28 * density).toInt()
        val h = (24 * density).toInt()
        layoutParams = LayoutParams(w, h).apply {
            marginStart = (6 * density).toInt()
        }
        background = GradientDrawable().apply {
            setColor(Color.parseColor("#2B2D32"))
            cornerRadius = 8f * density
        }
        setOnClickListener { onFlipPosition?.invoke() }
    }

    private val captionLabel = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
        setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        setTextColor(Color.parseColor("#F5F6F8"))
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        setLineSpacing(2f * density, 1.05f)
    }

    private val noticeLabel = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        setTextColor(Color.parseColor("#FFD54F"))
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        visibility = View.GONE
        val hPad = (10 * density).toInt()
        val vPad = (5 * density).toInt()
        setPadding(hPad, vPad, hPad, vPad)
        background = GradientDrawable().apply {
            setColor(Color.parseColor("#332917"))
            cornerRadius = 10f * density
            setStroke((1f * density).toInt(), Color.parseColor("#5C431C"))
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
            setColor(Color.parseColor("#F01D1E22"))
            cornerRadius = 20f * density
            setStroke((1.2f * density).toInt(), Color.parseColor("#3A3D45"))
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
            text = "🔊"
            contentDescription = "Repeat instruction"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(orbSize, orbSize).apply {
                marginEnd = (8 * density).toInt()
            }
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#4DA3FF"), Color.parseColor("#2962FF")),
            ).apply {
                shape = GradientDrawable.OVAL
            }
            setOnClickListener { onRepeat() }
        }

        backButton = makeActionButton("↩", "#2D2F35", "#D7DBE2", 0, weight = 0f, fixedWidthPx = (40 * density).toInt()) {
            onBack()
        }.apply {
            (layoutParams as LayoutParams).marginEnd = (8 * density).toInt()
        }

        nextButton = makeActionButton("Next ▸", "#373A42", "#FFFFFF", 0, weight = 1f) {
            onNext?.invoke() ?: onRepeat()
        }

        stopButton = makeActionButton("■", "#3D2224", "#FFFFFF", (8 * density).toInt(), weight = 0f, fixedWidthPx = orbSize) {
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
        bgHex: String,
        fgHex: String,
        startMarginPx: Int,
        weight: Float,
        fixedWidthPx: Int = 0,
        onClick: () -> Unit,
    ): Button = Button(context).apply {
        text = label
        contentDescription = label
        isAllCaps = false
        setTextColor(Color.parseColor(fgHex))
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
            setColor(Color.parseColor(bgHex))
            cornerRadius = 12f * density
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
            val btn = makeActionButton(label, "#00E676", "#101814", margin, weight = 1f) {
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
            stopButton.contentDescription = GuidedStrings.doneButton(activeLanguage)
            (stopButton.background as? GradientDrawable)?.setColor(Color.parseColor("#1E6F3D"))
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
        nextButton.alpha = if (hasNextHandler) 1f else 0.5f
        nextButton.text = if (stepIndex >= stepTotal) {
            GuidedStrings.doneButton(activeLanguage)
        } else {
            GuidedStrings.nextButton(activeLanguage)
        }
        nextButton.contentDescription = nextButton.text

        stopButton.visibility = View.VISIBLE
        stopButton.text = "■"
        stopButton.contentDescription = GuidedStrings.stopButton(activeLanguage)
        (stopButton.background as? GradientDrawable)?.setColor(Color.parseColor("#3D2224"))

        refreshFooterStatus()

        val speakable = if (!noticeText.isNullOrBlank()) "$captionText. $noticeText" else captionText
        val stepPrefix = GuidedStrings.stepOf(activeLanguage, currentStepIdx, currentStepTotal)
        announceIfTalkBackChanged("$stepPrefix. $speakable")
    }

    private fun refreshFooterStatus() {
        when {
            isCompletionState -> {
                statusDotBg.setColor(Color.parseColor("#00E676"))
                statusLabel.text = GuidedStrings.doneButton(activeLanguage)
            }
            isHoldState -> {
                statusDotBg.setColor(Color.parseColor("#FFB300"))
                statusLabel.text = GuidedStrings.stepOf(activeLanguage, currentStepIdx, currentStepTotal)
            }
            currentVoiceState == AssistantUiState.SPEAKING -> {
                statusDotBg.setColor(Color.parseColor("#00E676"))
                statusLabel.text = "${GuidedStrings.speakingStatus(activeLanguage)} · $currentStepIdx/$currentStepTotal"
            }
            else -> {
                statusDotBg.setColor(Color.parseColor("#00E676"))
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
