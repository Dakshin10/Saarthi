package ai.saarthi.net

import ai.saarthi.net.model.ElementDto
import ai.saarthi.net.model.ScreenDiffDto
import ai.saarthi.net.model.ScreenSnapshotDto
import ai.saarthi.resolve.StepResolver
import ai.saarthi.screen.RedactedElement
import ai.saarthi.screen.RedactedSnapshot

/**
 * Converts RedactedSnapshot to wire DTOs and computes compact diffs on same-screen updates.
 *
 * Invariant G3: accepts only RedactedSnapshot (never raw AccessibilityNodeInfo).
 */
object ScreenDiffBuilder {

    fun toDto(el: RedactedElement): ElementDto = ElementDto(
        id = el.id,
        role = el.role,
        text = el.text,
        desc = el.contentDesc,
        viewId = el.viewId,
        clickable = el.clickable,
        scrollable = el.scrollable,
        clickableAncestorId = el.clickableAncestorId,
        checked = el.checked,
        visible = el.visible,
        region = el.region,
        boundsNorm = el.boundsNorm.map { it.toDouble() },
    )

    fun toSnapshotDto(snapshot: RedactedSnapshot): ScreenSnapshotDto {
        val shortlist = StepResolver.shortlistForLiveAgent(snapshot.elements)
        return ScreenSnapshotDto(
            snapshotId = snapshot.snapshotId,
            packageName = snapshot.packageName,
            windowClass = snapshot.windowClass,
            screenSignature = snapshot.signature,
            uiLocaleGuess = snapshot.uiLocaleGuess,
            keyboardVisible = snapshot.imeVisible,
            sensitive = snapshot.isSensitive,
            truncated = snapshot.truncated || shortlist.elements.size < snapshot.elements.size,
            canScrollDown = shortlist.canScrollDown,
            elements = shortlist.elements.map(::toDto),
        )
    }

    /**
     * Returns a compact ScreenDiffDto when [prev] and [curr] share package and screen signature;
     * returns null when the screen changed so the caller sends a full ScreenSnapshotDto.
     */
    fun computeDiffOrNull(prev: RedactedSnapshot?, curr: RedactedSnapshot): ScreenDiffDto? {
        if (prev == null) return null
        if (prev.packageName != curr.packageName || prev.signature != curr.signature) {
            return null
        }

        val prevById = prev.elements.associateBy { it.id }
        val currById = curr.elements.associateBy { it.id }

        val added = mutableListOf<ElementDto>()
        val updated = mutableListOf<ElementDto>()
        val removedIds = mutableListOf<String>()

        for (el in curr.elements) {
            val old = prevById[el.id]
            if (old == null) {
                added.add(toDto(el))
            } else if (old != el) {
                updated.add(toDto(el))
            }
        }
        for (old in prev.elements) {
            if (!currById.containsKey(old.id)) {
                removedIds.add(old.id)
            }
        }

        return ScreenDiffDto(
            baseSnapshotId = prev.snapshotId,
            snapshotId = curr.snapshotId,
            packageName = curr.packageName,
            screenSignature = curr.signature,
            keyboardVisible = curr.imeVisible,
            sensitive = curr.isSensitive,
            truncated = curr.truncated,
            added = added,
            updated = updated,
            removedIds = removedIds,
        )
    }
}
