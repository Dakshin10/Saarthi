package ai.saarthi.screen

import ai.saarthi.safety.SensitiveScreenDetector

/**
 * ScreenNormalizer (P7, C9, C15, I1-I5):
 * - Caps elements at 60 (sets truncated=true when exceeded)
 * - Truncates text/desc to 80 chars
 * - Assigns snapshot-scoped IDs e0..e59 and 3x3 region
 * - Applies Redactor (fails closed: returns null if Redactor throws)
 * - Detects sensitive screens (deny-listed packages, password fields, OTPs)
 */
object ScreenNormalizer {
    const val MAX_ELEMENTS = 60
    const val MAX_TEXT_LEN = 80

    data class RawNode(
        val text: String?,
        val desc: String?,
        val viewId: String?,
        val role: String,
        val boundsNorm: List<Double>,
        val clickable: Boolean,
        val checked: Boolean?,
        val visible: Boolean,
        val isPassword: Boolean = false,
        val inputType: Int = 0,
        val scrollable: Boolean = false,
        val clickableAncestorId: String? = null,
    )

    /**
     * Full redacted snapshot for wire transmission / logging (Invariant G3).
     * Runs Redactor regexes and computes ScreenSignature SHA-256 hash.
     */
    fun normalizeAndRedact(
        snapshotId: String,
        packageName: String,
        windowClass: String?,
        rawNodes: List<RawNode>,
        imeVisible: Boolean = false,
    ): RedactedSnapshot? = buildSnapshot(
        snapshotId = snapshotId,
        packageName = packageName,
        windowClass = windowClass,
        rawNodes = rawNodes,
        imeVisible = imeVisible,
        redactAndHash = true,
    )

    /**
     * On-device fast snapshot used solely for local StepResolver & PostconditionEvaluator matching.
     * Skips heavy PII regexes and SHA-256 hashing so highlight boxes draw in < 5 ms.
     * Never pass this output over the network (Invariant G3).
     */
    fun buildLocalFastSnapshot(
        snapshotId: String,
        packageName: String,
        windowClass: String?,
        rawNodes: List<RawNode>,
        imeVisible: Boolean = false,
    ): RedactedSnapshot? = buildSnapshot(
        snapshotId = snapshotId,
        packageName = packageName,
        windowClass = windowClass,
        rawNodes = rawNodes,
        imeVisible = imeVisible,
        redactAndHash = false,
    )

    private fun buildSnapshot(
        snapshotId: String,
        packageName: String,
        windowClass: String?,
        rawNodes: List<RawNode>,
        imeVisible: Boolean,
        redactAndHash: Boolean,
    ): RedactedSnapshot? {
        return try {
            val localDetection = SensitiveScreenDetector.evaluate(packageName, rawNodes)
            var sensitive = localDetection.isSensitive
            val visibleNodes = rawNodes.filter { it.visible }
            val truncated = visibleNodes.size > MAX_ELEMENTS
            val capped = visibleNodes.take(MAX_ELEMENTS)

            val elements = capped.mapIndexed { idx, node ->
                val isPwd = node.isPassword || SensitiveScreenDetector.isPasswordInputType(node.role, node.inputType)
                if (isPwd) {
                    sensitive = true
                }
                val rawText = if (isPwd) null else node.text?.take(MAX_TEXT_LEN)
                val rawDesc = if (isPwd) null else node.desc?.take(MAX_TEXT_LEN)

                val outText = rawText?.let {
                    if (Redactor.isSensitiveOtpContext(it)) sensitive = true
                    if (redactAndHash) Redactor.redactText(it) else it
                }
                val outDesc = rawDesc?.let {
                    if (Redactor.isSensitiveOtpContext(it)) sensitive = true
                    if (redactAndHash) Redactor.redactText(it) else it
                }

                RedactedElement(
                    id = "e$idx",
                    text = outText,
                    contentDesc = outDesc,
                    viewId = node.viewId,
                    role = if (node.isPassword) "password_field" else node.role,
                    boundsNorm = node.boundsNorm.map { it.toFloat() },
                    region = computeRegion(node.boundsNorm),
                    clickable = node.clickable,
                    visible = node.visible,
                    scrollable = node.scrollable,
                    clickableAncestorId = node.clickableAncestorId,
                    checked = node.checked,
                )
            }

            val signature = if (redactAndHash) {
                ScreenSignature.compute(packageName, windowClass, elements)
            } else {
                ""
            }
            RedactedSnapshot(
                snapshotId = snapshotId,
                packageName = packageName,
                windowClass = windowClass,
                elements = elements,
                truncated = truncated,
                imeVisible = imeVisible,
                uiLocaleGuess = null,
                signature = signature,
                isSensitive = sensitive,
            )
        } catch (_: Throwable) {
            // Fail closed (G3): never send unredacted data on exception
            null
        }
    }

    private fun computeRegion(bounds: List<Double>): String {
        if (bounds.size < 4) return "middle_center"
        val cx = (bounds[0] + bounds[2]) / 2.0
        val cy = (bounds[1] + bounds[3]) / 2.0
        val col = when {
            cx < 0.33 -> "left"
            cx < 0.67 -> "center"
            else -> "right"
        }
        val row = when {
            cy < 0.33 -> "top"
            cy < 0.67 -> "middle"
            else -> "bottom"
        }
        return "${row}_${col}"
    }
}
