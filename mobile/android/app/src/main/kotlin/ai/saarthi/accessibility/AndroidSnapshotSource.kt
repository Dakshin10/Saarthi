package ai.saarthi.accessibility

import ai.saarthi.resolve.GuidanceConfig
import ai.saarthi.screen.ScreenSnapshot
import ai.saarthi.screen.SnapshotBuilder
import ai.saarthi.screen.SnapshotBuilder.PxRect
import ai.saarthi.screen.SnapshotBuilder.RawTreeNode
import ai.saarthi.screen.SnapshotBuilder.RawWindow
import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/**
 * Thin Android adapter: walks every window's tree once, copies plain values into
 * [RawTreeNode]s and hands them to the pure [SnapshotBuilder].
 *
 * Never keeps AccessibilityNodeInfo references past this call; on API < 33 every node it
 * obtained is recycled. Read-only: it never performs actions on any node.
 */
class AndroidSnapshotSource(private val service: AccessibilityService) {

    private var nextId = 0L

    fun capture(activityClass: String?, nowMs: Long): ScreenSnapshot? {
        val windows = runCatching { service.windows }.getOrNull().orEmpty()
        if (windows.isEmpty()) return null
        val (screenW, screenH) = readPhysicalScreenSize(service)
        val rawWindows = ArrayList<RawWindow>(windows.size)
        val rawNodes = ArrayList<RawTreeNode>()
        val rect = Rect()
        windows.forEachIndexed { wi, win ->
            win.getBoundsInScreen(rect)
            val root = runCatching { win.root }.getOrNull()
            val pkg = root?.packageName?.toString().orEmpty()
            rawWindows.add(RawWindow(wi, win.type, pkg, win.layer, PxRect(rect.left, rect.top, rect.right, rect.bottom)))
            if (root != null && win.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY && pkg != OWN_PACKAGE) {
                walk(root, wi, rawNodes)
            } else {
                recycle(root)
            }
        }
        return SnapshotBuilder.build(
            snapshotId = ++nextId,
            windows = rawWindows,
            nodes = rawNodes,
            screenW = screenW,
            screenH = screenH,
            activityClass = activityClass,
            nowMs = nowMs,
        )
    }

    /** Iterative DFS (pre-order) with a visit budget; keeps parent indexes for ancestry. */
    private fun walk(root: AccessibilityNodeInfo, windowIndex: Int, out: MutableList<RawTreeNode>) {
        val stack = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        stack.addLast(root to -1)
        val rect = Rect()
        var visited = 0
        while (stack.isNotEmpty()) {
            val (node, parentIdx) = stack.removeLast()
            if (visited++ >= GuidanceConfig.MAX_VISIT_NODES) {
                recycle(node)
                continue
            }
            node.getBoundsInScreen(rect)
            val actions = node.actionList
            val myIdx = out.size
            out.add(
                RawTreeNode(
                    parentIndex = parentIdx,
                    windowIndex = windowIndex,
                    className = node.className?.toString(),
                    resourceId = node.viewIdResourceName,
                    text = if (node.isPassword) null else node.text?.toString(),
                    desc = node.contentDescription?.toString(),
                    bounds = PxRect(rect.left, rect.top, rect.right, rect.bottom),
                    clickable = node.isClickable || actions.any { it.id == AccessibilityNodeInfo.ACTION_CLICK },
                    enabled = node.isEnabled,
                    checkable = node.isCheckable,
                    checked = node.isChecked,
                    scrollable = node.isScrollable,
                    visible = node.isVisibleToUser,
                    canScrollForward = actions.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD },
                    canScrollBackward = actions.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD },
                    isPassword = node.isPassword,
                ),
            )
            // Push children in reverse so they pop in natural order.
            for (i in node.childCount - 1 downTo 0) {
                node.getChild(i)?.let { stack.addLast(it to myIdx) }
            }
            recycle(node)
        }
    }

    @Suppress("DEPRECATION")
    private fun recycle(node: AccessibilityNodeInfo?) {
        if (node != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            runCatching { node.recycle() }
        }
    }

    companion object {
        private const val OWN_PACKAGE = "ai.saarthi"

        /** Full physical screen size matching AccessibilityNodeInfo.getBoundsInScreen & OverlayManager. */
        fun readPhysicalScreenSize(context: Context): Pair<Int, Int> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bounds = runCatching {
                    context.getSystemService(WindowManager::class.java)?.currentWindowMetrics?.bounds
                }.getOrNull()
                if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                    return bounds.width() to bounds.height()
                }
            }
            val dm = context.resources.displayMetrics
            return dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
        }
    }
}
