package ai.saarthi.resolve

import ai.saarthi.screen.ScreenSnapshot
import ai.saarthi.screen.SignatureScorer

/**
 * Back guidance that works on every phone (Guidance Engine v2, Phase 7). Guide-only: Saarthi
 * shows where Back is and explains it; it never presses Back (no performGlobalAction).
 */
object BackNavigation {

    enum class NavMode { THREE_BUTTON, TWO_BUTTON, GESTURE, UNKNOWN }

    /** `Settings.Secure "navigation_mode"`: 0 = three-button, 1 = two-button, 2 = gesture. */
    fun navModeFromSetting(value: Int?): NavMode = when (value) {
        0 -> NavMode.THREE_BUTTON
        1 -> NavMode.TWO_BUTTON
        2 -> NavMode.GESTURE
        else -> NavMode.UNKNOWN
    }

    /** Fallback when the setting is unreadable: a visible SystemUI Back node means buttons. */
    fun refineWithSnapshot(mode: NavMode, snap: ScreenSnapshot): NavMode {
        if (mode != NavMode.UNKNOWN) return mode
        return if (systemBackNode(snap) != null) NavMode.THREE_BUTTON else NavMode.GESTURE
    }

    sealed class BackTarget {
        /** Explicit close/cancel control of a popup, sheet or dialog. */
        data class CloseControl(val nodeId: String, val label: String) : BackTarget()
        /** Tap outside the popup/sheet (the scrim); [regionNorm] is the area to highlight. */
        data class TapOutside(val regionNorm: List<Float>) : BackTarget()
        /** In-app toolbar Up arrow ("Navigate up"). Preferred: visible and inside the app. */
        data class InAppUp(val nodeId: String) : BackTarget()
        /** System nav-bar Back button (three/two-button navigation). */
        data class SystemBack(val nodeId: String) : BackTarget()
        /** Gesture navigation: nothing to tap; show an animated left-edge swipe hint. */
        data object GestureHint : BackTarget()
    }

    private val SYSTEM_BACK_LABELS = listOf("Back", "பின்செல்", "பின்", "वापस", "पीछे")

    fun resolveBackTarget(snap: ScreenSnapshot, mode: NavMode, activeStepLabels: List<String> = emptyList()): BackTarget {
        if (snap.isOverlayWindowOnTop) {
            val top = snap.topWindowNodes()
            StepResolver.resolveDialogDismissTarget(snap.toResolverSnapshot(top), activeStepLabels)?.let { (id, label) ->
                return BackTarget.CloseControl(id, label)
            }
            outsideRegion(snap)?.let { return BackTarget.TapOutside(it) }
        }
        StepResolver.resolveBackTarget(snap.toResolverSnapshot())?.let { return BackTarget.InAppUp(it) }
        if (mode != NavMode.GESTURE) {
            systemBackNode(snap)?.let { return BackTarget.SystemBack(it) }
        }
        return BackTarget.GestureHint
    }

    fun systemBackNode(snap: ScreenSnapshot): String? =
        snap.systemNodes().firstOrNull { n ->
            n.visible && (
                n.resourceId.orEmpty().endsWith(":id/back") ||
                    SignatureScorer.labelMatches(SYSTEM_BACK_LABELS, listOfNotNull(n.desc, n.text))
                )
        }?.id

    /** Largest screen band not covered by the top popup/sheet window (where "tap outside" lands). */
    private fun outsideRegion(snap: ScreenSnapshot): List<Float>? {
        val top = snap.windows.filter { !it.isIme && it.kind != ai.saarthi.net.model.WindowKind.SYSTEM }
            .maxByOrNull { it.layer } ?: return null
        val b = top.boundsNorm
        if (b.size < 4) return null
        val bands = listOf(
            listOf(0f, 0f, 1f, b[1]),
            listOf(0f, b[3], 1f, 1f),
        ).filter { (it[3] - it[1]) > MIN_OUTSIDE_BAND }
        return bands.maxByOrNull { it[3] - it[1] }
    }

    private const val MIN_OUTSIDE_BAND = 0.08f
}
