package ai.saarthi.screen

import ai.saarthi.net.model.WindowKind

/**
 * On-device-only screen model used for verification (Guidance Engine v2, Phase 2).
 *
 * Never sent to the backend: it can hold unredacted labels. Anything that leaves the
 * device must go through [ScreenNormalizer.normalizeAndRedact] instead.
 * Holds no AccessibilityNodeInfo references, so it is safe to keep across events.
 */
data class SnapWindow(
    val kind: WindowKind,
    val packageName: String,
    val layer: Int,
    val boundsNorm: List<Float>,
    val isIme: Boolean = false,
)

data class SnapNode(
    val id: String,
    val resourceId: String?,
    val className: String?,
    val role: String,
    val text: String?,
    val desc: String?,
    val boundsNorm: List<Float>,
    val clickable: Boolean = false,
    val enabled: Boolean = true,
    val checked: Boolean? = null,
    val scrollable: Boolean = false,
    val visible: Boolean = true,
    val parentId: String? = null,
    val clickableAncestorId: String? = null,
    val canScrollForward: Boolean = false,
    val canScrollBackward: Boolean = false,
    val isPassword: Boolean = false,
    val isTitle: Boolean = false,
    val isLoadingIndicator: Boolean = false,
    val windowKind: WindowKind = WindowKind.APPLICATION,
    val packageName: String? = null,
) {
    val isInteractive: Boolean get() = clickable || scrollable || checked != null

    /** Structural token `(resource_id, class)` that ignores text, for fingerprints. */
    val structuralToken: String
        get() = "${resourceId.orEmpty()}|${className.orEmpty().substringAfterLast('.')}"
}

data class ScreenSnapshot(
    val snapshotId: Long,
    val packageName: String,
    val windows: List<SnapWindow>,
    val activityClass: String?,
    val nodes: List<SnapNode>,
    val imeVisible: Boolean = false,
    val capturedAtMs: Long = 0L,
) {
    private val byId: Map<String, SnapNode> by lazy { nodes.associateBy { it.id } }

    fun node(id: String?): SnapNode? = id?.let { byId[it] }

    /** Kind of the topmost non-system, non-IME window (what the user is looking at). */
    val topWindowKind: WindowKind
        get() = windows.filter { !it.isIme && it.kind != WindowKind.SYSTEM }
            .maxByOrNull { it.layer }?.kind ?: WindowKind.APPLICATION

    val isOverlayWindowOnTop: Boolean
        get() = topWindowKind == WindowKind.DIALOG ||
            topWindowKind == WindowKind.POPUP_MENU ||
            topWindowKind == WindowKind.BOTTOM_SHEET

    val titleTexts: List<String>
        get() = nodes.filter { it.isTitle && it.visible }.mapNotNull { it.text?.trim()?.takeIf(String::isNotEmpty) }

    val isLoading: Boolean get() = nodes.any { it.isLoadingIndicator && it.visible }

    fun interactiveFingerprint(): Set<String> =
        nodes.asSequence().filter { it.isInteractive }.map { it.structuralToken }.toSet()

    /** Nodes in the topmost window only (e.g. the dialog/popup content). */
    fun topWindowNodes(): List<SnapNode> {
        val kind = topWindowKind
        if (kind == WindowKind.APPLICATION) return nodes
        val inTop = nodes.filter { it.windowKind == kind }
        return inTop.ifEmpty { nodes }
    }

    fun isAncestor(ancestorId: String, nodeId: String): Boolean {
        var cur = node(nodeId)?.parentId
        var guard = 0
        while (cur != null && guard++ < MAX_ANCESTOR_WALK) {
            if (cur == ancestorId) return true
            cur = node(cur)?.parentId
        }
        return false
    }

    /**
     * Adapter to the existing resolver/evaluator types. Local use only: this does not
     * redact, so the result must never be sent off-device.
     */
    fun toResolverSnapshot(nodesOverride: List<SnapNode>? = null): RedactedSnapshot {
        val source = (nodesOverride ?: nodes).filter { it.visible }
        return RedactedSnapshot(
            snapshotId = "snap_$snapshotId",
            packageName = packageName,
            windowClass = activityClass,
            elements = source.map { n ->
                RedactedElement(
                    id = n.id,
                    text = n.text,
                    contentDesc = n.desc,
                    viewId = n.resourceId,
                    role = n.role,
                    boundsNorm = n.boundsNorm,
                    region = regionOf(n.boundsNorm),
                    clickable = n.clickable,
                    visible = n.visible,
                    scrollable = n.scrollable,
                    clickableAncestorId = n.clickableAncestorId,
                    checked = n.checked,
                )
            },
            truncated = false,
            imeVisible = imeVisible,
            uiLocaleGuess = null,
            signature = "local_$snapshotId",
        )
    }

    companion object {
        private const val MAX_ANCESTOR_WALK = 64

        fun regionOf(b: List<Float>): String {
            if (b.size < 4) return "middle_center"
            val cx = (b[0] + b[2]) / 2f
            val cy = (b[1] + b[3]) / 2f
            val row = when {
                cy < 1f / 3f -> "top"
                cy < 2f / 3f -> "middle"
                else -> "bottom"
            }
            val col = when {
                cx < 1f / 3f -> "left"
                cx < 2f / 3f -> "center"
                else -> "right"
            }
            return "${row}_$col"
        }
    }
}
