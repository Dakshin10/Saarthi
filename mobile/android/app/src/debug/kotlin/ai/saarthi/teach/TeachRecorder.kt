package ai.saarthi.teach

import ai.saarthi.screen.RedactedElement
import ai.saarthi.screen.RedactedSnapshot
import ai.saarthi.screen.Redactor

/**
 * Debug-only state machine for human Teach Mode recordings.
 * Never tap/act on the user's device; strictly observes redacted accessibility steps.
 * Zero typed text is stored on `user_types` steps and sensitive screens halt immediately.
 */
class TeachRecorder {

    var isRecording: Boolean = false
        private set

    var abortedReason: String? = null
        private set

    private var seedTaskId: String? = null
    private var packageName: String = ""
    private var appVersionCode: Long = 0L
    private var oemFamily: String = "aosp"
    private var osSkin: String = "stock"
    private var osBuild: String = ""
    private var uiLocale: String = "en"
    private val steps = mutableListOf<TeachStepRecord>()
    private var lastAfterSnapshot: RedactedSnapshot? = null

    fun start(
        seedTaskId: String?,
        packageName: String,
        oemFamily: String,
        osSkin: String = "stock",
        osBuild: String = "",
        uiLocale: String = "en",
        appVersionCode: Long = 0L,
    ) {
        this.seedTaskId = seedTaskId
        this.packageName = packageName
        this.oemFamily = oemFamily
        this.osSkin = osSkin
        this.osBuild = osBuild
        this.uiLocale = uiLocale
        this.appVersionCode = appVersionCode
        this.steps.clear()
        this.lastAfterSnapshot = null
        this.abortedReason = null
        this.isRecording = true
    }

    fun onUserTap(
        beforeSnap: RedactedSnapshot,
        afterSnap: RedactedSnapshot,
        clickedElementId: String,
        stepType: String = "tap",
        isSensitive: Boolean = false,
        timestampMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (!isRecording) return false
        if (checkSensitive(beforeSnap, afterSnap, isSensitive)) {
            return false
        }
        val el = beforeSnap.elements.firstOrNull { it.id == clickedElementId } ?: return false
        val safeText = safeRedact(el.text)
        val safeDesc = safeRedact(el.contentDesc)
        val effectiveType = when {
            stepType != "tap" -> stepType
            el.checked != null -> "toggle"
            else -> "tap"
        }
        steps.add(
            TeachStepRecord(
                index = steps.size + 1,
                stepType = effectiveType,
                beforeSignature = beforeSnap.signature,
                afterSignature = afterSnap.signature,
                viewId = el.viewId,
                contentDesc = safeDesc,
                text = safeText,
                className = el.role,
                region = el.region,
                boundsNorm = el.boundsNorm,
                postconditionLabels = extractSafeLabels(afterSnap),
                postconditionPackage = afterSnap.packageName,
                localeIndependent = !el.viewId.isNullOrBlank(),
                timestampMs = timestampMs,
            )
        )
        lastAfterSnapshot = afterSnap
        return true
    }

    /**
     * Records a `user_types` step without storing any text typed by the teacher.
     */
    fun onTextInputEvent(
        beforeSnap: RedactedSnapshot,
        afterSnap: RedactedSnapshot,
        targetElementId: String?,
        isSensitive: Boolean = false,
        timestampMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (!isRecording) return false
        if (checkSensitive(beforeSnap, afterSnap, isSensitive)) {
            return false
        }
        val el: RedactedElement? = targetElementId?.let { tid ->
            beforeSnap.elements.firstOrNull { it.id == tid }
        }
        steps.add(
            TeachStepRecord(
                index = steps.size + 1,
                stepType = "user_types",
                beforeSignature = beforeSnap.signature,
                afterSignature = afterSnap.signature,
                viewId = el?.viewId,
                contentDesc = safeRedact(el?.contentDesc),
                text = null, // Never store user-typed content
                className = el?.role ?: "input",
                region = el?.region,
                boundsNorm = el?.boundsNorm ?: emptyList(),
                postconditionLabels = extractSafeLabels(afterSnap),
                postconditionPackage = afterSnap.packageName,
                localeIndependent = !el?.viewId.isNullOrBlank(),
                timestampMs = timestampMs,
            )
        )
        lastAfterSnapshot = afterSnap
        return true
    }

    fun finish(): TeachRecordingPayload? {
        if (!isRecording && abortedReason == null) return null
        val doneWhen = lastAfterSnapshot?.let { extractSafeLabels(it) } ?: emptyList()
        val payload = TeachRecordingPayload(
            seedTaskId = seedTaskId,
            packageName = packageName,
            appVersionCode = appVersionCode,
            oemFamily = oemFamily,
            osSkin = osSkin,
            osBuild = osBuild,
            uiLocale = uiLocale,
            steps = if (abortedReason != null) emptyList() else steps.toList(),
            doneWhenLabels = if (abortedReason != null) emptyList() else doneWhen,
            completed = abortedReason == null && steps.isNotEmpty(),
            abortedReason = abortedReason,
        )
        isRecording = false
        return payload
    }

    fun cancel() {
        isRecording = false
        steps.clear()
        lastAfterSnapshot = null
        abortedReason = "cancelled"
    }

    private fun checkSensitive(
        beforeSnap: RedactedSnapshot,
        afterSnap: RedactedSnapshot,
        explicitSensitive: Boolean,
    ): Boolean {
        if (explicitSensitive || beforeSnap.isSensitive || afterSnap.isSensitive) {
            haltSensitive()
            return true
        }
        val allTexts = (beforeSnap.elements + afterSnap.elements)
            .flatMap { listOfNotNull(it.text, it.contentDesc) }
        if (allTexts.any { Redactor.isSensitiveOtpContext(it) }) {
            haltSensitive()
            return true
        }
        return false
    }

    private fun haltSensitive() {
        abortedReason = "sensitive_screen"
        isRecording = false
        steps.clear()
        lastAfterSnapshot = null
    }

    private fun safeRedact(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val clean = Redactor.redactText(raw).trim()
        return clean.ifEmpty { null }
    }

    private fun extractSafeLabels(snapshot: RedactedSnapshot): List<String> =
        snapshot.elements
            .asSequence()
            .filter { it.visible }
            .mapNotNull { el -> safeRedact(el.text) ?: safeRedact(el.contentDesc) }
            .distinct()
            .take(6)
            .toList()
}
