package ai.saarthi.crawl

import ai.saarthi.net.model.LocalizedTextDto
import ai.saarthi.net.model.NavAppDto
import ai.saarthi.net.model.NavElementDto
import ai.saarthi.net.model.NavScreenDto
import ai.saarthi.net.model.SelectorFallbackDto
import ai.saarthi.screen.RedactedSnapshot
import ai.saarthi.screen.Redactor
import ai.saarthi.screen.ScreenNormalizer
import java.security.MessageDigest

/**
 * Pure JVM-testable crawler perception & safety analyzer:
 * - Normalizes & redacts a captured tree via ScreenNormalizer + Redactor
 * - Computes stable ScreenSignature
 * - Collapses repeated content-list sibling rows to index 0 (structural selector only, no text)
 * - Flags terminal controls (Switch/CheckBox/RadioButton/SeekBar/EditText) & blocklisted buttons
 * - Extracts ordered fallback NavElementDto / TargetSelector objects
 */
object CrawlerTreeTools {

    data class RawBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        fun isEmpty(): Boolean = right <= left || bottom <= top
        fun centerX(): Float = (left + right) / 2f
        fun centerY(): Float = (top + bottom) / 2f
    }

    data class RawTreeNode(
        val id: String,
        val viewId: String?,
        val className: String?,
        val text: String?,
        val contentDesc: String?,
        val bounds: RawBounds,
        val clickable: Boolean,
        val checked: Boolean?,
        val visible: Boolean,
        val isPassword: Boolean,
        val scrollable: Boolean,
        val indexInParent: Int,
        val parentClassName: String?,
        val parentViewId: String?,
        val childClassSignature: String,
        val children: List<RawTreeNode> = emptyList(),
    )

    data class ClickCandidate(
        val rawNodeId: String,
        val selector: NavElementDto,
        val selectorKey: String,
    )

    data class AnalyzedScreen(
        val snapshot: RedactedSnapshot,
        val screenDto: NavScreenDto,
        val clickCandidates: List<ClickCandidate>,
        val terminalCount: Int,
        val blockedCount: Int,
        val collapsedListRowsCount: Int,
        val hasScrollableContainer: Boolean,
    )

    private val LIST_CONTAINER_CLASSES = setOf(
        "recyclerview",
        "listview",
        "gridview",
    )

    private val CONTENT_LIST_VIEW_ID_HINTS = listOf(
        "conversations_list",
        "contact_row",
        "contacts_list",
        "chat_list",
        "message_list",
        "call_log",
        "status_list",
        "apps_list",
        "picker_list",
        "wifi_list",
    )

    private val CONTENT_SUBTREE_TIMESTAMP_OR_CHAT_REGEX = Regex(
        """(\b\d{1,2}:\d{2}(\s?[aApP][mM])?\b|\b(today|yesterday)\b|\+\d{1,3}\s?\d{5,}|@)""",
        RegexOption.IGNORE_CASE,
    )

    fun regionHintForBounds(
        bounds: RawBounds,
        screenW: Float,
        screenH: Float,
        viewId: String? = null,
    ): String {
        val vid = viewId.orEmpty().lowercase()
        val cyNorm = bounds.centerY() / screenH.coerceAtLeast(1f)
        val cxNorm = bounds.centerX() / screenW.coerceAtLeast(1f)
        if (("overflow" in vid || "menu" in vid) && cyNorm < 0.18f && cxNorm > 0.72f) {
            return "overflow_menu"
        }
        return when {
            cyNorm < 0.14f -> if (cxNorm > 0.80f && "menu" in vid) "overflow_menu" else "top_bar"
            cyNorm > 0.88f -> "bottom_bar"
            cyNorm < 0.50f -> "upper_half"
            else -> "lower_half"
        }
    }

    fun isContentListContainer(container: RawTreeNode): Boolean {
        val containerCls = container.className.orEmpty().lowercase().substringAfterLast('.')
        if (containerCls !in LIST_CONTAINER_CLASSES && "recyclerview" !in containerCls && "listview" !in containerCls) {
            return false
        }
        val vid = container.viewId.orEmpty().lowercase()
        if (CONTENT_LIST_VIEW_ID_HINTS.any { it in vid }) {
            return true
        }
        val clickableChildren = container.children.filter { it.visible && it.clickable }
        if (clickableChildren.size < 2) return false

        val childVids = clickableChildren.mapNotNull { it.viewId?.lowercase() }
        if (childVids.any { cv -> CONTENT_LIST_VIEW_ID_HINTS.any { hint -> hint in cv } }) {
            return true
        }

        // Detect repeated user-content rows (e.g., chat previews / contacts with timestamps, phones, or PII)
        val sameShapeCount = clickableChildren
            .groupingBy { "${it.viewId.orEmpty()}|${it.childClassSignature}" }
            .eachCount()
            .values
            .maxOrNull() ?: 0
        if (sameShapeCount >= 2) {
            val dynamicContentHits = clickableChildren.count { child ->
                val txt = collectSubtreeLabels(child).joinToString(" ")
                CONTENT_SUBTREE_TIMESTAMP_OR_CHAT_REGEX.containsMatchIn(txt) ||
                    Redactor.redactText(txt) != txt
            }
            if (dynamicContentHits >= 1) return true
            // Very long homogeneous lists (>10 identical non-settings rows like Contacts / Installed apps)
            if (clickableChildren.size > 10 && sameShapeCount == clickableChildren.size) {
                return true
            }
        }
        return false
    }

    fun buildTargetSelector(
        node: RawTreeNode,
        screenW: Float,
        screenH: Float,
        systemLang: String,
        isTerminal: Boolean = false,
        structuralOnly: Boolean = false,
    ): NavElementDto {
        val regionHint = regionHintForBounds(node.bounds, screenW, screenH, node.viewId)
        val lang = systemLang.lowercase().take(2).let { if (it in setOf("en", "ta", "hi")) it else "en" }

        val cleanText = if (structuralOnly || node.isPassword) {
            null
        } else {
            firstMeaningfulText(node)?.take(ScreenNormalizer.MAX_TEXT_LEN)?.let { Redactor.redactText(it) }
        }
        val cleanDesc = if (structuralOnly || node.isPassword) {
            null
        } else {
            node.contentDesc?.trim()?.takeIf { it.isNotEmpty() }?.take(ScreenNormalizer.MAX_TEXT_LEN)
                ?.let { Redactor.redactText(it) }
        }

        val localizedText = when {
            cleanText == null -> LocalizedTextDto()
            lang == "ta" -> LocalizedTextDto(ta = cleanText)
            lang == "hi" -> LocalizedTextDto(hi = cleanText)
            else -> LocalizedTextDto(en = cleanText)
        }

        val selectors = buildList {
            if (!node.viewId.isNullOrBlank()) {
                add(SelectorFallbackDto(kind = "resource_id", value = node.viewId))
            }
            if (!structuralOnly && cleanText != null) {
                add(SelectorFallbackDto(kind = "text", value = cleanText, text = localizedText))
            }
            if (!structuralOnly && cleanDesc != null) {
                add(SelectorFallbackDto(kind = "content_desc", value = cleanDesc))
            }
            if (!node.className.isNullOrBlank()) {
                add(SelectorFallbackDto(kind = "class_name", value = node.className))
            }
            add(SelectorFallbackDto(kind = "region_hint", value = regionHint))
            if (structuralOnly || node.indexInParent >= 0) {
                add(SelectorFallbackDto(kind = "index_among_siblings", index = node.indexInParent.coerceAtLeast(0)))
            }
        }

        return NavElementDto(
            resourceId = node.viewId,
            text = localizedText,
            contentDesc = cleanDesc,
            className = node.className,
            regionHint = regionHint,
            indexAmongSiblings = node.indexInParent.coerceAtLeast(0),
            controlKind = CrawlBlocklist.controlKindForClass(node.className),
            isTerminal = isTerminal,
            structuralOnly = structuralOnly,
            selectors = selectors,
        )
    }

    fun selectorKey(selector: NavElementDto): String {
        val raw = selector.toJson().toString()
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    fun analyzeScreen(
        snapshotId: String,
        app: NavAppDto,
        windowClass: String?,
        root: RawTreeNode,
        screenW: Float,
        screenH: Float,
        timestampIso: String? = null,
    ): AnalyzedScreen? {
        val flatNodes = mutableListOf<RawTreeNode>()
        val contentRowIds = mutableSetOf<String>()
        val skippedContentRowIds = mutableSetOf<String>()
        var collapsedCount = 0
        var hasScrollable = false

        fun walk(node: RawTreeNode, clickableAncestor: RawTreeNode?) {
            if (!node.visible || node.bounds.isEmpty()) return
            if (node.scrollable) hasScrollable = true

            if (isContentListContainer(node)) {
                val rowChildren = node.children.filter { it.visible && !it.bounds.isEmpty() }
                var keptFirst = false
                for (row in rowChildren) {
                    if (!keptFirst && row.clickable) {
                        keptFirst = true
                        contentRowIds.add(row.id)
                    } else {
                        skippedContentRowIds.add(row.id)
                        collapsedCount++
                    }
                }
            }

            if (node.id in skippedContentRowIds) return

            flatNodes.add(node)
            val nextClickable = if (node.clickable) node else clickableAncestor
            for (child in node.children) {
                walk(child, nextClickable)
            }
        }
        walk(root, null)

        val rawNormalizerNodes = flatNodes.map { node ->
            val scrubRow = node.id in contentRowIds
            ScreenNormalizer.RawNode(
                text = if (scrubRow) null else node.text,
                desc = if (scrubRow) null else node.contentDesc,
                viewId = node.viewId,
                role = mapNormalizedRole(node.className),
                boundsNorm = listOf(
                    (node.bounds.left / screenW).toDouble().coerceIn(0.0, 1.0),
                    (node.bounds.top / screenH).toDouble().coerceIn(0.0, 1.0),
                    (node.bounds.right / screenW).toDouble().coerceIn(0.0, 1.0),
                    (node.bounds.bottom / screenH).toDouble().coerceIn(0.0, 1.0),
                ),
                clickable = node.clickable,
                checked = node.checked,
                visible = node.visible,
                isPassword = node.isPassword,
            )
        }

        val snapshot = ScreenNormalizer.normalizeAndRedact(
            snapshotId = snapshotId,
            packageName = app.packageName,
            windowClass = windowClass,
            rawNodes = rawNormalizerNodes,
        ) ?: return null

        val sensitive = CrawlBlocklist.isSensitiveScreen(snapshot)
        val screenElements = mutableListOf<NavElementDto>()
        val candidates = mutableListOf<ClickCandidate>()
        var terminalCount = 0
        var blockedCount = 0

        for (node in flatNodes) {
            val isCollapsedRow = node.id in contentRowIds
            val labels = if (isCollapsedRow) emptyArray() else collectSubtreeLabels(node).toTypedArray()

            // Always inspect non-clickable terminal widgets (e.g. switches inside non-clickable row wrappers, SeekBars, EditTexts)
            if (CrawlBlocklist.isTerminalControl(node.className)) {
                val termSel = buildTargetSelector(
                    node, screenW, screenH, app.systemLang,
                    isTerminal = true,
                    structuralOnly = isCollapsedRow,
                )
                screenElements.add(termSel)
                terminalCount++
                continue
            }

            if (!node.clickable) continue

            // If clickable row wraps an embedded terminal widget (Switch/CheckBox/RadioButton/SeekBar/EditText),
            // treat the row as terminal too so the crawler NEVER toggles a setting!
            val hasTerminalChild = !isCollapsedRow && hasDirectTerminalDescendant(node)
            if (hasTerminalChild) {
                val termSel = buildTargetSelector(
                    node, screenW, screenH, app.systemLang,
                    isTerminal = true,
                    structuralOnly = false,
                )
                screenElements.add(termSel)
                terminalCount++
                continue
            }

            if (!isCollapsedRow && CrawlBlocklist.matchesBlocklist(*labels)) {
                blockedCount++
                continue
            }

            // Skip toolbar "Navigate up" back buttons since BFS returns via GLOBAL_ACTION_BACK
            val descLower = node.contentDesc?.trim()?.lowercase().orEmpty()
            val regHint = regionHintForBounds(node.bounds, screenW, screenH, node.viewId)
            if (regHint == "top_bar" && descLower in setOf("navigate up", "back", "collapse")) {
                continue
            }

            val selector = buildTargetSelector(
                node, screenW, screenH, app.systemLang,
                isTerminal = false,
                structuralOnly = isCollapsedRow,
            )
            screenElements.add(selector)
            if (!sensitive) {
                candidates.add(
                    ClickCandidate(
                        rawNodeId = node.id,
                        selector = selector,
                        selectorKey = selectorKey(selector),
                    )
                )
            }
        }

        val screenDto = NavScreenDto(
            signature = snapshot.signature,
            app = app,
            breadcrumb = null,
            windowClass = windowClass,
            isSensitive = sensitive,
            firstSeen = timestampIso,
            lastVerified = timestampIso,
            source = "crawl",
            elements = screenElements,
        )

        return AnalyzedScreen(
            snapshot = snapshot,
            screenDto = screenDto,
            clickCandidates = candidates,
            terminalCount = terminalCount,
            blockedCount = blockedCount,
            collapsedListRowsCount = collapsedCount,
            hasScrollableContainer = hasScrollable,
        )
    }

    private fun hasDirectTerminalDescendant(node: RawTreeNode): Boolean {
        for (c in node.children) {
            if (CrawlBlocklist.isTerminalControl(c.className)) return true
            if (!c.clickable && hasDirectTerminalDescendant(c)) return true
        }
        return false
    }

    fun collectSubtreeLabels(node: RawTreeNode): List<String> {
        val out = mutableListOf<String>()
        node.text?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
        node.contentDesc?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
        for (child in node.children.take(6)) {
            out.addAll(collectSubtreeLabels(child))
        }
        return out
    }

    private fun firstMeaningfulText(node: RawTreeNode): String? {
        node.text?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        for (child in node.children.take(6)) {
            firstMeaningfulText(child)?.let { return it }
        }
        return null
    }

    private fun mapNormalizedRole(className: String?): String {
        val c = className.orEmpty().lowercase()
        return when {
            "imagebutton" in c -> "image_button"
            "button" in c -> "button"
            "edittext" in c -> "edit_text"
            "radiobutton" in c -> "radio"
            "checkbox" in c -> "checkbox"
            "switch" in c -> "switch"
            "textview" in c -> "text"
            "imageview" in c -> "image"
            else -> "other"
        }
    }
}
