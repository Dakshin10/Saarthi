package ai.saarthi.screen

/**
 * RedactedSnapshot — the only snapshot type that may leave the device.
 *
 * Invariant G3: BackendClient only accepts this type (enforced at compile time).
 * This is a pure data class; no raw AccessibilityNodeInfo references are retained.
 */
data class RedactedSnapshot(
    val snapshotId: String,
    val packageName: String,
    val windowClass: String?,
    val elements: List<RedactedElement>,
    val truncated: Boolean,
    val imeVisible: Boolean,
    val uiLocaleGuess: String?,
    val signature: String,
    val isSensitive: Boolean = false,
)

data class RedactedElement(
    val id: String,  // e0–e59, snapshot-scoped
    val text: String?,
    val contentDesc: String?,
    val viewId: String?,
    val role: String,
    val boundsNorm: List<Float>,  // [left, top, right, bottom] in [0,1]
    val region: String,  // 3×3 grid cell
    val clickable: Boolean,
    val visible: Boolean,
    val scrollable: Boolean = false,
    val clickableAncestorId: String? = null,
    val checked: Boolean? = null,
)
