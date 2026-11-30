package ai.saarthi.screen

import ai.saarthi.net.model.WindowKind
import ai.saarthi.resolve.GuidanceConfig

/**
 * Pure builder: flat accessibility tree dump -> [ScreenSnapshot].
 *
 * The Android side ([ai.saarthi.accessibility.AndroidSnapshotSource]) copies plain values out of
 * AccessibilityNodeInfo into [RawTreeNode]s and recycles the nodes; everything here is unit-testable.
 */
object SnapshotBuilder {

    /** Mirrors android.view.accessibility.AccessibilityWindowInfo type constants. */
    const val WINDOW_TYPE_APPLICATION = 1
    const val WINDOW_TYPE_INPUT_METHOD = 2
    const val WINDOW_TYPE_SYSTEM = 3
    const val WINDOW_TYPE_ACCESSIBILITY_OVERLAY = 4

    private const val OWN_PACKAGE = "ai.saarthi"

    data class PxRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val isEmpty: Boolean get() = right <= left || bottom <= top
        val area: Long get() = if (isEmpty) 0L else (right - left).toLong() * (bottom - top).toLong()
    }

    data class RawWindow(
        val index: Int,
        val type: Int,
        val packageName: String,
        val layer: Int,
        val bounds: PxRect,
    )

    data class RawTreeNode(
        val parentIndex: Int,
        val windowIndex: Int,
        val className: String?,
        val resourceId: String?,
        val text: String?,
        val desc: String?,
        val bounds: PxRect,
        val clickable: Boolean = false,
        val enabled: Boolean = true,
        val checkable: Boolean = false,
        val checked: Boolean = false,
        val scrollable: Boolean = false,
        val visible: Boolean = true,
        val canScrollForward: Boolean = false,
        val canScrollBackward: Boolean = false,
        val isPassword: Boolean = false,
    )

    fun build(
        snapshotId: Long,
        windows: List<RawWindow>,
        nodes: List<RawTreeNode>,
        screenW: Int,
        screenH: Int,
        activityClass: String? = null,
        imeVisible: Boolean = false,
        nowMs: Long = 0L,
    ): ScreenSnapshot {
        val w = screenW.coerceAtLeast(1).toFloat()
        val h = screenH.coerceAtLeast(1).toFloat()
        val usableWindows = windows.filter {
            it.type != WINDOW_TYPE_ACCESSIBILITY_OVERLAY && it.packageName != OWN_PACKAGE
        }
        val lowestAppLayer = usableWindows.filter { it.type == WINDOW_TYPE_APPLICATION }.minOfOrNull { it.layer }
        val nodesByWindow = nodes.groupBy { it.windowIndex }
        val snapByWindowIndex = usableWindows.associate { win ->
            val kind = classifyWindow(win, nodesByWindow[win.index].orEmpty(), w, h, win.layer == lowestAppLayer)
            win.index to SnapWindow(
                kind = kind,
                packageName = win.packageName,
                layer = win.layer,
                boundsNorm = norm(win.bounds, w, h),
                isIme = win.type == WINDOW_TYPE_INPUT_METHOD,
            )
        }
        val primaryPackage = usableWindows
            .filter { it.type == WINDOW_TYPE_APPLICATION }
            .maxByOrNull { it.layer }?.packageName.orEmpty()

        val kept = selectNodes(nodes, snapByWindowIndex.keys, h)
        val idOf = HashMap<Int, String>(kept.indices.size * 2)
        kept.indices.forEachIndexed { pos, original -> idOf[original] = "n$pos" }

        val maxAncestorArea = w * h * GuidanceConfig.MAX_CLICKABLE_ANCESTOR_AREA_RATIO
        val snapNodes = kept.indices.map { i ->
            val n = nodes[i]
            val win = snapByWindowIndex.getValue(n.windowIndex)
            SnapNode(
                id = idOf.getValue(i),
                resourceId = n.resourceId?.takeIf { it.isNotBlank() },
                className = n.className,
                role = roleFor(n.className),
                text = n.text?.takeIf { it.isNotBlank() },
                desc = n.desc?.takeIf { it.isNotBlank() },
                boundsNorm = norm(n.bounds, w, h),
                clickable = n.clickable,
                enabled = n.enabled,
                checked = if (n.checkable) n.checked else null,
                scrollable = n.scrollable,
                visible = n.visible,
                parentId = nearestKeptAncestor(nodes, i, idOf),
                clickableAncestorId = if (n.clickable) null else clickableAncestor(nodes, i, idOf, maxAncestorArea),
                canScrollForward = n.canScrollForward,
                canScrollBackward = n.canScrollBackward,
                isPassword = n.isPassword,
                isTitle = i in kept.titles,
                isLoadingIndicator = isLoadingNode(n),
                windowKind = win.kind,
                packageName = win.packageName,
            )
        }
        return ScreenSnapshot(
            snapshotId = snapshotId,
            packageName = primaryPackage,
            windows = snapByWindowIndex.values.toList(),
            activityClass = activityClass,
            nodes = snapNodes,
            imeVisible = imeVisible || snapByWindowIndex.values.any { it.isIme },
            capturedAtMs = nowMs,
        )
    }

    private class Selection(val indices: List<Int>, val titles: Set<Int>)

    /** Keeps meaningful nodes in DFS order, capped at MAX_SCAN_NODES; title/toolbar/loading nodes are never dropped. */
    private fun selectNodes(nodes: List<RawTreeNode>, usableWindowIndexes: Set<Int>, screenH: Float): Selection {
        val inToolbar = BooleanArray(nodes.size)
        val titles = HashSet<Int>()
        val priority = ArrayList<Int>()
        val rest = ArrayList<Int>()
        nodes.forEachIndexed { i, n ->
            val parentToolbar = n.parentIndex in 0 until i && inToolbar[n.parentIndex]
            inToolbar[i] = parentToolbar || isToolbarContainer(n)
            if (n.windowIndex !in usableWindowIndexes || !n.visible || n.bounds.isEmpty) return@forEachIndexed
            val title = isTitleNode(n, inToolbar[i], screenH)
            if (title) titles.add(i)
            when {
                title || isLoadingNode(n) || (inToolbar[i] && isMeaningful(n)) -> priority.add(i)
                isMeaningful(n) -> rest.add(i)
            }
        }
        val budget = (GuidanceConfig.MAX_SCAN_NODES - priority.size).coerceAtLeast(0)
        return Selection((priority + rest.take(budget)).sorted(), titles)
    }

    fun classifyWindow(win: RawWindow, winNodes: List<RawTreeNode>, screenW: Float, screenH: Float, isLowestAppWindow: Boolean): WindowKind {
        if (win.type != WINDOW_TYPE_APPLICATION) return WindowKind.SYSTEM
        val b = norm(win.bounds, screenW, screenH)
        val width = b[2] - b[0]
        val height = b[3] - b[1]
        val fullscreen = width * height >= GuidanceConfig.FULLSCREEN_AREA_RATIO
        val structural = structuralKind(winNodes)
        if (structural == WindowKind.BOTTOM_SHEET) return structural
        if (structural != null && (!isLowestAppWindow || !fullscreen)) return structural
        if (fullscreen) return WindowKind.APPLICATION
        if (width >= GuidanceConfig.SHEET_MIN_WIDTH && b[3] >= GuidanceConfig.SHEET_BOTTOM_MIN && b[1] >= GuidanceConfig.SHEET_TOP_MIN) {
            return WindowKind.BOTTOM_SHEET
        }
        val cx = (b[0] + b[2]) / 2f
        val cy = (b[1] + b[3]) / 2f
        val centered = kotlin.math.abs(cx - 0.5f) <= GuidanceConfig.DIALOG_CENTER_TOLERANCE &&
            kotlin.math.abs(cy - 0.5f) <= GuidanceConfig.DIALOG_CENTER_TOLERANCE * 2f
        return if (centered) WindowKind.DIALOG else WindowKind.POPUP_MENU
    }

    private fun structuralKind(nodes: List<RawTreeNode>): WindowKind? {
        if (nodes.any { "bottom_sheet" in it.resourceId.orEmpty().lowercase() || "bottomsheet" in it.className.orEmpty().lowercase() }) {
            return WindowKind.BOTTOM_SHEET
        }
        for (n in nodes) {
            val rid = n.resourceId.orEmpty().lowercase()
            val cls = n.className.orEmpty().lowercase()
            if ("dropdownlistview" in cls || "menupopup" in cls || "listpopup" in cls) return WindowKind.POPUP_MENU
            if (rid.endsWith(":id/alerttitle") || rid.endsWith(":id/parentpanel") || "alertdialog" in cls) return WindowKind.DIALOG
        }
        return null
    }

    fun roleFor(className: String?): String {
        val c = className.orEmpty().lowercase()
        return when {
            "imagebutton" in c -> "image_button"
            "radiobutton" in c -> "radio"
            "button" in c -> "button"
            "edittext" in c -> "edit_text"
            "checkbox" in c -> "checkbox"
            "switch" in c || "toggle" in c -> "switch"
            "textview" in c -> "text"
            "imageview" in c -> "image"
            "recyclerview" in c || "listview" in c || "scrollview" in c -> "scroll_view"
            else -> "other"
        }
    }

    private fun isToolbarContainer(n: RawTreeNode): Boolean {
        val cls = n.className.orEmpty().lowercase()
        val rid = n.resourceId.orEmpty().lowercase()
        return "toolbar" in cls || "actionbar" in cls || "appbar" in cls ||
            "toolbar" in rid || "action_bar" in rid || "app_bar" in rid
    }

    private fun isTitleNode(n: RawTreeNode, inToolbar: Boolean, screenH: Float): Boolean {
        val txt = n.text?.trim().orEmpty()
        if (txt.length !in GuidanceConfig.TITLE_MIN_CHARS..GuidanceConfig.TITLE_MAX_CHARS) return false
        if (n.bounds.top / screenH > GuidanceConfig.TITLE_BAND_MAX_Y) return false
        if (n.clickable) return false
        val rid = n.resourceId.orEmpty().lowercase()
        return inToolbar || "title" in rid
    }

    private fun isLoadingNode(n: RawTreeNode): Boolean {
        if (!n.visible || n.bounds.isEmpty) return false
        val cls = n.className.orEmpty().lowercase()
        val rid = n.resourceId.orEmpty().lowercase()
        if ("progressbar" in cls || "circularprogress" in cls || "swiperefresh" in cls) return true
        val isContainer = "layout" in cls || "viewgroup" in cls || "scrollview" in cls || "recyclerview" in cls
        if (isContainer) return false
        return rid.endsWith("progress") ||
            rid.endsWith("progress_bar") ||
            rid.endsWith("spinner") ||
            rid.endsWith("loading_indicator") ||
            rid.endsWith("loading_spinner") ||
            "loading" in rid
    }

    private fun isMeaningful(n: RawTreeNode): Boolean =
        !n.text.isNullOrBlank() || !n.desc.isNullOrBlank() || n.clickable || n.scrollable || n.checkable ||
            n.resourceId.orEmpty().contains("overflow", ignoreCase = true)

    private fun nearestKeptAncestor(nodes: List<RawTreeNode>, i: Int, idOf: Map<Int, String>): String? {
        var p = nodes[i].parentIndex
        var guard = 0
        while (p in nodes.indices && guard++ < nodes.size) {
            idOf[p]?.let { return it }
            p = nodes[p].parentIndex
        }
        return null
    }

    /** Nearest clickable ancestor of reasonable size (<= 60% of the screen), else none. */
    private fun clickableAncestor(nodes: List<RawTreeNode>, i: Int, idOf: Map<Int, String>, maxArea: Float): String? {
        var p = nodes[i].parentIndex
        var guard = 0
        while (p in nodes.indices && guard++ < nodes.size) {
            val anc = nodes[p]
            if (anc.clickable) {
                return if (anc.bounds.area <= maxArea) idOf[p] else null
            }
            p = anc.parentIndex
        }
        return null
    }

    private fun norm(r: PxRect, w: Float, h: Float): List<Float> = listOf(
        (r.left / w).coerceIn(0f, 1f),
        (r.top / h).coerceIn(0f, 1f),
        (r.right / w).coerceIn(0f, 1f),
        (r.bottom / h).coerceIn(0f, 1f),
    )
}
