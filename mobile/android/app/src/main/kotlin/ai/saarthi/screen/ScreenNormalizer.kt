package ai.saarthi.screen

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

    private val DENY_PACKAGES = setOf(
        "com.google.android.apps.nbu.paisa.user",
        "com.phonepe.app",
        "net.one97.paytm",
        "in.org.npci.upiapp",
    )

    fun isDenyListedPackage(packageName: String): Boolean = packageName in DENY_PACKAGES

    /** Text extraction fallback for empty input fields: text -> hintText. */
    fun resolveNodeText(rawText: String?, hintText: String?): String? =
        rawText?.takeIf { it.isNotBlank() } ?: hintText?.takeIf { it.isNotBlank() }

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
    )

    fun normalizeAndRedact(
        snapshotId: String,
        packageName: String,
        windowClass: String?,
        rawNodes: List<RawNode>,
        imeVisible: Boolean = false,
        allowedTargetLabels: Set<String> = emptySet(),
    ): RedactedSnapshot? {
        return try {
            val isDenyPkg = packageName in DENY_PACKAGES
            var sensitive = isDenyPkg
            val visibleNodes = rawNodes.filter { it.visible }
            val truncated = visibleNodes.size > MAX_ELEMENTS
            val capped = visibleNodes.withIndex()
                .sortedWith(
                    compareByDescending<IndexedValue<RawNode>> { it.value.clickable }
                        .thenByDescending { !it.value.text.isNullOrBlank() || !it.value.desc.isNullOrBlank() }
                        .thenByDescending { !it.value.viewId.isNullOrBlank() }
                        .thenBy { it.index },
                )
                .take(MAX_ELEMENTS)
                .map { it.value }

            val elements = capped.mapIndexed { idx, node ->
                if (node.isPassword) {
                    sensitive = true
                }
                val rawText = if (node.isPassword) null else node.text?.take(MAX_TEXT_LEN)
                val rawDesc = if (node.isPassword) null else node.desc?.take(MAX_TEXT_LEN)

                val redactedText = rawText?.let {
                    if (Redactor.isSensitiveOtpContext(it)) sensitive = true
                    Redactor.redactChatRowText(packageName, node.viewId, it, allowedTargetLabels)
                }
                val redactedDesc = rawDesc?.let {
                    if (Redactor.isSensitiveOtpContext(it)) sensitive = true
                    Redactor.redactChatRowText(packageName, node.viewId, it, allowedTargetLabels)
                }

                RedactedElement(
                    id = "e$idx",
                    text = redactedText,
                    contentDesc = redactedDesc,
                    viewId = node.viewId,
                    role = if (node.isPassword) "password_field" else node.role,
                    boundsNorm = node.boundsNorm.map { it.toFloat() },
                    region = computeRegion(node.boundsNorm),
                    clickable = node.clickable,
                    visible = node.visible,
                    checked = node.checked,
                )
            }

            val signature = ScreenSignature.compute(packageName, windowClass, elements)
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
