package ai.saarthi.replay

import ai.saarthi.net.model.WindowKind
import ai.saarthi.screen.ScreenSnapshot
import ai.saarthi.screen.SnapNode
import ai.saarthi.screen.SnapWindow

/** Fixture builders for on-device [ScreenSnapshot]s used by unit and replay tests. */
object Fx {
    private var seq = 0L
    private val FULL = listOf(0f, 0f, 1f, 1f)

    fun node(
        id: String,
        text: String? = null,
        desc: String? = null,
        rid: String? = null,
        cls: String = "android.widget.TextView",
        role: String? = null,
        b: List<Float> = listOf(0.05f, 0.30f, 0.95f, 0.36f),
        clickable: Boolean = false,
        checked: Boolean? = null,
        enabled: Boolean = true,
        title: Boolean = false,
        loading: Boolean = false,
        scrollable: Boolean = false,
        parentId: String? = null,
        ancestorId: String? = null,
        kind: WindowKind = WindowKind.APPLICATION,
        canFwd: Boolean = false,
        canBack: Boolean = false,
        visible: Boolean = true,
        password: Boolean = false,
    ) = SnapNode(
        id = id,
        resourceId = rid,
        className = cls,
        role = role ?: ai.saarthi.screen.SnapshotBuilder.roleFor(cls),
        text = text,
        desc = desc,
        boundsNorm = b,
        clickable = clickable,
        enabled = enabled,
        checked = checked,
        scrollable = scrollable,
        visible = visible,
        parentId = parentId,
        clickableAncestorId = ancestorId,
        canScrollForward = canFwd,
        canScrollBackward = canBack,
        isPassword = password,
        isTitle = title,
        isLoadingIndicator = loading,
        windowKind = kind,
    )

    fun title(text: String, rid: String = "com.app:id/toolbar_title") =
        node("t_${text.hashCode()}", text = text, rid = rid, b = listOf(0.15f, 0.04f, 0.7f, 0.09f), title = true)

    fun row(id: String, text: String, rid: String = "android:id/title", y: Float = 0.3f) =
        node(id, text = text, rid = rid, clickable = true, cls = "android.widget.LinearLayout", role = "link_or_row",
            b = listOf(0.0f, y, 1.0f, y + 0.07f))

    fun screen(
        pkg: String,
        vararg nodes: SnapNode,
        top: WindowKind = WindowKind.APPLICATION,
        activity: String? = null,
        ime: Boolean = false,
        topPkg: String = pkg,
    ): ScreenSnapshot {
        val windows = buildList {
            add(SnapWindow(WindowKind.APPLICATION, pkg, 1, FULL))
            if (top != WindowKind.APPLICATION) add(SnapWindow(top, topPkg, 2, listOf(0.5f, 0.05f, 0.98f, 0.5f)))
            if (ime) add(SnapWindow(WindowKind.SYSTEM, "com.google.android.inputmethod.latin", 3, listOf(0f, 0.6f, 1f, 1f), isIme = true))
        }
        return ScreenSnapshot(
            snapshotId = ++seq,
            packageName = if (top != WindowKind.APPLICATION) topPkg else pkg,
            windows = windows,
            activityClass = activity,
            nodes = nodes.toList(),
            imeVisible = ime,
        )
    }
}
