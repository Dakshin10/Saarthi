package ai.saarthi.resolve

import ai.saarthi.net.model.TargetSpecDto
import ai.saarthi.screen.RedactedElement
import ai.saarthi.screen.RedactedSnapshot
import java.text.Normalizer
import java.util.Locale

/**
 * StepResolver — fast-path on-device matcher (P11, 01 §6, hardened with ScreenSaathi TargetResolver).
 *
 * Ranked word-boundary scoring (never raw substring `.contains()` on labels so "call" cannot match "Recall"):
 *   exact text/desc match            0.45
 *   separator-stripped normalized    0.42  (e.g. "wi-fi" == "wifi")
 *   word-prefix / tokenRatio>=0.85   0.38
 *   whole-word boundary (\b...\b)    0.35
 *   viewId contains hint             0.25
 *   role matches                     0.10
 *   bounds in region_hint            0.10
 *   node is clickable                0.10
 *   node visible (required)
 */
object StepResolver {
    data class ResolveResult(
        val status: Status,
        val elementId: String? = null,
        val score: Float = 0f,
        val reason: String = "",
    )

    enum class Status { RESOLVED, AMBIGUOUS, NOT_FOUND }

    private data class ScoredCandidate(
        val element: RedactedElement,
        val score: Float,
    )

    fun resolve(spec: TargetSpecDto, snapshot: RedactedSnapshot, oem: String? = null): ResolveResult {
        if (spec.packageName != null && snapshot.packageName != spec.packageName) {
            return ResolveResult(Status.NOT_FOUND, reason = "package_mismatch")
        }

        val scored = snapshot.elements
            .filter { it.visible }
            .map { el -> ScoredCandidate(el, scoreElement(spec, el, oem)) }
            .filter { it.score > 0f }
            .sortedWith(
                compareByDescending<ScoredCandidate> { it.score }
                    .thenByDescending { it.element.clickable || it.element.clickableAncestorId != null }
                    .thenBy { boundsArea(it.element.boundsNorm) }
            )

        if (scored.isEmpty()) {
            return ResolveResult(Status.NOT_FOUND, reason = "no_candidates")
        }

        val best = scored[0]
        // Two overlapping elements (e.g. a label inside its clickable button container) represent one target.
        val rivals = scored.drop(1).filter { cand ->
            (best.score - cand.score) < 0.15f && !boundsOverlap(best.element.boundsNorm, cand.element.boundsNorm)
        }

        // Threshold 0.55 allows a clickable exact-text element (0.45 + 0.10 = 0.55) to resolve cleanly
        // when role/viewId hints are unspecified (e.g. live Android trees).
        if (best.score >= 0.55f && rivals.isEmpty()) {
            return ResolveResult(Status.RESOLVED, elementId = best.element.id, score = best.score)
        }
        if (best.score >= 0.55f && rivals.isNotEmpty()) {
            return ResolveResult(Status.AMBIGUOUS, score = best.score, reason = "close_tie")
        }
        return ResolveResult(Status.NOT_FOUND, score = best.score, reason = "below_threshold")
    }

    private fun oemSpecificLabels(spec: TargetSpecDto, oem: String?): List<String> {
        val key = oem?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return emptyList()
        return spec.oemLabels.entries
            .firstOrNull { it.key.trim().lowercase() == key }
            ?.value
            .orEmpty()
    }

    private fun scoreElement(spec: TargetSpecDto, el: RedactedElement, oem: String? = null): Float {
        var score = 0f
        val oemLabelsNorm = oemSpecificLabels(spec, oem).map { normalizeText(it) }.filter { it.isNotEmpty() }
        val labelsNorm = if (oemLabelsNorm.isNotEmpty()) {
            oemLabelsNorm
        } else {
            spec.labels.map { normalizeText(it) }.filter { it.isNotEmpty() }
        }
        val candidates = listOfNotNull(el.text, el.contentDesc)
            .map { normalizeText(it) }
            .filter { it.isNotEmpty() }

        val labelScore = when {
            candidates.any { c -> labelsNorm.any { l -> c == l } } -> 0.48f
            candidates.any { c -> labelsNorm.any { l -> stripped(c).isNotEmpty() && stripped(c) == stripped(l) } } -> 0.45f
            candidates.any { c ->
                labelsNorm.any { l ->
                    startsWithWord(c, l) ||
                        tokenRatio(c, l) >= 0.85f ||
                        (minOf(c.length, l.length) >= 4 && normalizedEditSimilarity(c, l) >= 0.85f)
                }
            } -> 0.38f
            candidates.any { c -> labelsNorm.any { l -> containsWord(c, l) } } -> 0.35f
            else -> 0f
        }
        val oemBonus = if (oemLabelsNorm.isNotEmpty() && candidates.any { c -> oemLabelsNorm.any { l -> c == l || stripped(c) == stripped(l) } }) {
            0.03f
        } else {
            0f
        }
        val isActionable = el.clickable ||
            el.clickableAncestorId != null ||
            el.role == "edit_text" ||
            el.role == "text_field"
        val viewIdMatched = isActionable &&
            el.viewId != null &&
            spec.viewIdHints.any { hint -> hint.isNotBlank() && el.viewId.contains(hint, ignoreCase = true) }
        if (labelScore == 0f && !viewIdMatched) {
            return 0f
        }

        score += labelScore + oemBonus
        if (viewIdMatched) {
            score += 0.25f
        }
        if (spec.roles.isNotEmpty() && el.role in spec.roles) {
            score += 0.10f
        }
        if (spec.regionHint != null && el.region == spec.regionHint) {
            score += 0.10f
        }
        if (isActionable) {
            score += 0.10f
        }
        return score
    }

    enum class Confidence { HIGH, LOW }

    /**
     * Guidance Engine v2 resolution (Phase 8). Unlike [resolve], a close tie is not a dead end:
     * it is broken with `context` (ancestor id/class, sibling text) and `position_prior`; if it is
     * still tied, the best candidate is returned with [Confidence.LOW] so the overlay can show a
     * softer ring and speak a position cue.
     */
    data class Resolution(
        val status: Status,
        /** Matched node id. */
        val elementId: String? = null,
        /** Node to highlight: nearest reasonable clickable ancestor of the match, else the match. */
        val highlightId: String? = null,
        val score: Float = 0f,
        val confidence: Confidence = Confidence.HIGH,
        val disabled: Boolean = false,
    ) {
        val isFound: Boolean get() = status == Status.RESOLVED && highlightId != null
    }

    private const val CONTEXT_BONUS = 0.10f
    private const val POSITION_PRIOR_BONUS = 0.05f

    fun resolveOnSnapshot(
        spec: TargetSpecDto,
        snap: ai.saarthi.screen.ScreenSnapshot,
        oem: String? = null,
    ): Resolution {
        if (spec.packageName != null && snap.packageName != spec.packageName) {
            return Resolution(Status.NOT_FOUND)
        }
        val redacted = snap.toResolverSnapshot()
        val scored = redacted.elements
            .filter { it.visible }
            .map { el -> ScoredCandidate(el, scoreElement(spec, el, oem)) }
            .filter { it.score > 0f }
            .map { c -> ScoredCandidate(c.element, c.score + tieBreakBonus(spec, c.element, snap)) }
            .sortedWith(
                compareByDescending<ScoredCandidate> { it.score }
                    .thenByDescending { it.element.clickable || it.element.clickableAncestorId != null }
                    .thenBy { boundsArea(it.element.boundsNorm) }
            )
        val best = scored.firstOrNull() ?: return Resolution(Status.NOT_FOUND)
        if (best.score < GuidanceConfig.RESOLVE_THRESHOLD) return Resolution(Status.NOT_FOUND, score = best.score)
        val tied = scored.drop(1).any { cand ->
            (best.score - cand.score) < GuidanceConfig.AMBIGUITY_GAP &&
                !boundsOverlap(best.element.boundsNorm, cand.element.boundsNorm)
        }
        val node = snap.node(best.element.id)
        val highlight = node?.clickableAncestorId ?: best.element.id
        val disabled = node != null && (!node.enabled || snap.node(node.clickableAncestorId)?.enabled == false)
        return Resolution(
            status = Status.RESOLVED,
            elementId = best.element.id,
            highlightId = highlight,
            score = best.score,
            confidence = if (tied) Confidence.LOW else Confidence.HIGH,
            disabled = disabled,
        )
    }

    private fun tieBreakBonus(spec: TargetSpecDto, el: RedactedElement, snap: ai.saarthi.screen.ScreenSnapshot): Float {
        var bonus = 0f
        val ctx = spec.context
        if (ctx != null) {
            val ancestors = ancestorsOf(el.id, snap)
            ctx.ancestorResourceId?.let { rid -> if (ancestors.any { it.resourceId == rid }) bonus += CONTEXT_BONUS }
            ctx.ancestorClass?.let { cls -> if (ancestors.any { it.className.orEmpty().endsWith(cls) }) bonus += CONTEXT_BONUS }
            if (ctx.siblingTextAny.isNotEmpty()) {
                val parent = snap.node(el.id)?.parentId
                val siblingTexts = snap.nodes.filter { it.parentId == parent && it.id != el.id }.mapNotNull { it.text ?: it.desc }
                if (ai.saarthi.screen.SignatureScorer.labelMatches(ctx.siblingTextAny, siblingTexts)) bonus += CONTEXT_BONUS
            }
        }
        val prior = spec.positionPrior
        if (prior != null && positionMatches(prior, el.boundsNorm)) bonus += POSITION_PRIOR_BONUS
        return bonus
    }

    private fun ancestorsOf(id: String, snap: ai.saarthi.screen.ScreenSnapshot): List<ai.saarthi.screen.SnapNode> {
        val out = ArrayList<ai.saarthi.screen.SnapNode>()
        var cur = snap.node(id)?.parentId
        var guard = 0
        while (cur != null && guard++ < MAX_ANCESTOR_DEPTH) {
            val n = snap.node(cur) ?: break
            out.add(n)
            cur = n.parentId
        }
        return out
    }

    private const val MAX_ANCESTOR_DEPTH = 32

    /** `top_right`, `bottom_bar`, `top_right_region`, or any 3x3 region name. */
    fun positionMatches(prior: String, b: List<Float>): Boolean {
        if (b.size < 4) return false
        val p = prior.lowercase().removeSuffix("_region")
        val cx = (b[0] + b[2]) / 2f
        val cy = (b[1] + b[3]) / 2f
        return when (p) {
            "bottom_bar" -> cy >= BOTTOM_BAR_MIN_Y
            "top_bar" -> cy <= TOP_BAR_MAX_Y
            else -> ai.saarthi.screen.ScreenSnapshot.regionOf(b) == p ||
                (p == "top_right" && cx >= TOP_RIGHT_MIN_X && cy <= TOP_BAR_MAX_Y)
        }
    }

    private const val BOTTOM_BAR_MIN_Y = 0.85f
    private const val TOP_BAR_MAX_Y = 0.16f
    private const val TOP_RIGHT_MIN_X = 0.65f

    /**
     * True when less than [GuidanceConfig.MIN_VISIBLE_FRACTION] of the target's height lies inside the
     * visible band (below the toolbar/status bar, above the nav bar): guide a scroll instead of
     * highlighting a sliver.
     */
    fun isClipped(boundsNorm: List<Float>, visibleTop: Float, visibleBottom: Float): Boolean {
        if (boundsNorm.size < 4) return false
        val h = boundsNorm[3] - boundsNorm[1]
        if (h <= 0f) return true
        val visible = (minOf(boundsNorm[3], visibleBottom) - maxOf(boundsNorm[1], visibleTop)).coerceAtLeast(0f)
        return visible / h < GuidanceConfig.MIN_VISIBLE_FRACTION
    }

    private val BACK_LABEL_KEYWORDS = setOf(
        "navigate up",
        "back",
        "go back",
        "close",
        "பின்செல்",
        "பின்னால்",
        "மூடு",
        "वापस",
        "पीछे",
        "बंद करें",
    )

    private val BACK_VIEW_ID_HINTS = listOf(
        "navigate_up",
        "nav_back",
        "back_button",
        "btn_back",
        "action_back",
        "close_button",
        "toolbar_back",
    )

    private val DIALOG_DISMISS_KEYWORDS = listOf(
        "not now",
        "later",
        "no thanks",
        "skip",
        "dismiss",
        "cancel",
        "close",
        "இப்போது வேண்டாம்",
        "பிறகு",
        "बाद में",
        "अभी नहीं",
        "रद्द करें",
    )

    /**
     * Resolves an on-screen Back / Navigate-Up / Close button so wrong-screen recovery
     * can spotlight the exact control the user should tap.
     */
    fun resolveBackTarget(snapshot: RedactedSnapshot): String? {
        val candidates = snapshot.elements.filter {
            it.visible && (it.clickable || it.clickableAncestorId != null)
        }
        var bestId: String? = null
        var bestScore = 0f

        for (el in candidates) {
            val labels = listOfNotNull(el.contentDesc, el.text)
                .map { normalizeText(it) }
                .filter { it.isNotEmpty() }
            val vid = el.viewId.orEmpty().lowercase(Locale.ROOT)
            val inTopLeft = el.region == "top_left" ||
                (el.boundsNorm.size >= 4 && el.boundsNorm[0] <= 0.20f && el.boundsNorm[1] <= 0.18f)

            var score = 0f
            if (labels.any { lbl -> lbl in BACK_LABEL_KEYWORDS || BACK_LABEL_KEYWORDS.any { kw -> containsWord(lbl, kw) } }) {
                score = maxOf(score, if (inTopLeft) 1.2f else 1.0f)
            }
            if (vid.isNotEmpty() && BACK_VIEW_ID_HINTS.any { h -> h in vid }) {
                score = maxOf(score, if (inTopLeft) 1.05f else 0.85f)
            }
            if (inTopLeft && "toolbar" in vid) {
                score = maxOf(score, 0.85f)
            }
            if (score == 0f && inTopLeft && el.boundsNorm.size >= 4) {
                val width = (el.boundsNorm[2] - el.boundsNorm[0]).coerceAtLeast(0f)
                val height = (el.boundsNorm[3] - el.boundsNorm[1]).coerceAtLeast(0f)
                val unlabeled = labels.isEmpty() || labels.all { it.length <= 2 }
                if (unlabeled && width in 0.02f..0.22f && height in 0.02f..0.15f &&
                    el.role in setOf("image_button", "button", "image", "other")
                ) {
                    score = 0.70f
                }
            }

            if (score > bestScore) {
                bestScore = score
                bestId = el.id
            }
        }
        return bestId
    }

    /**
     * Resolves an unexpected modal/dialog dismiss button (e.g., "Not now", "Later")
     * while ignoring labels that belong to the active step itself.
     */
    fun resolveDialogDismissTarget(
        snapshot: RedactedSnapshot,
        activeStepLabels: List<String> = emptyList(),
    ): Pair<String, String>? {
        val excluded = activeStepLabels.map { normalizeText(it) }.filter { it.isNotEmpty() }.toSet()
        for (el in snapshot.elements) {
            if (!el.visible || !(el.clickable || el.clickableAncestorId != null)) continue
            val rawLabel = el.text?.trim()?.takeIf { it.isNotEmpty() }
                ?: el.contentDesc?.trim()?.takeIf { it.isNotEmpty() }
                ?: continue
            val norm = normalizeText(rawLabel)
            if (norm in excluded) continue
            val matchedKw = DIALOG_DISMISS_KEYWORDS.firstOrNull { kw ->
                kw !in excluded && (norm == kw || containsWord(norm, kw))
            }
            if (matchedKw != null) {
                return el.id to rawLabel
            }
        }
        return null
    }

    /**
     * Unicode NFKC + zero-width strip + Latin diacritic strip + whitespace collapse.
     * Preserves Tamil and Devanagari dependent vowel signs/viramas so Indic words keep distinct shapes.
     */
    fun normalizeForLocaleMatch(s: String): String {
        val zeroWidthStripped = s.replace(Regex("[\\u200B-\\u200D\\uFEFF]"), "")
        val nfkc = Normalizer.normalize(zeroWidthStripped, Normalizer.Form.NFKC)
        val nfd = Normalizer.normalize(nfkc, Normalizer.Form.NFD)
        val latinDiacriticsStripped = nfd.replace(Regex("[\\u0300-\\u036F]"), "")
        return Normalizer.normalize(latinDiacriticsStripped, Normalizer.Form.NFC)
            .replace(Regex("\\s+"), " ")
            .trim()
            .lowercase(Locale.ROOT)
    }

    /** Normalized Levenshtein similarity in [0f, 1f] for minor OEM phrasing/typo tolerance. */
    fun normalizedEditSimilarity(a: String, b: String): Float {
        if (a == b) return 1f
        if (a.isEmpty() || b.isEmpty()) return 0f
        val maxLen = maxOf(a.length, b.length)
        if (maxLen > 96) return 0f
        val prev = IntArray(b.length + 1) { it }
        val curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            val ca = a[i - 1]
            for (j in 1..b.length) {
                val cost = if (ca == b[j - 1]) 0 else 1
                curr[j] = minOf(
                    curr[j - 1] + 1,
                    prev[j] + 1,
                    prev[j - 1] + cost,
                )
            }
            System.arraycopy(curr, 0, prev, 0, prev.size)
        }
        return 1f - (prev[b.length].toFloat() / maxLen.toFloat())
    }

    private fun normalizeText(s: String): String = normalizeForLocaleMatch(s)

    /** Drops separators so "wi-fi", "wi fi", and "wifi" compare equal. */
    private fun stripped(s: String): String = s.replace(Regex("[^\\p{L}\\p{N}]"), "")

    private fun startsWithWord(haystack: String, needle: String): Boolean {
        if (needle.isEmpty()) return false
        if (haystack == needle || haystack.startsWith("$needle ")) return true
        val sh = stripped(haystack)
        val sn = stripped(needle)
        return sn.isNotEmpty() && sh.startsWith(sn) && sh.length <= sn.length * 2
    }

    private fun containsWord(haystack: String, needle: String): Boolean {
        if (needle.isEmpty()) return false
        return Regex("(?<!\\p{L})${Regex.escape(needle)}(?!\\p{L})").containsMatchIn(haystack)
    }

    private fun boundsArea(b: List<Float>): Float {
        if (b.size < 4) return Float.MAX_VALUE
        val w = (b[2] - b[0]).coerceAtLeast(0f)
        val h = (b[3] - b[1]).coerceAtLeast(0f)
        return w * h
    }

    private fun boundsOverlap(a: List<Float>, b: List<Float>): Boolean {
        if (a.size < 4 || b.size < 4) return false
        return a[0] < b[2] && a[2] > b[0] && a[1] < b[3] && a[3] > b[1]
    }

    private fun tokenRatio(a: String, b: String): Float {
        if (a == b) return 1f
        if (a.isEmpty() || b.isEmpty()) return 0f
        val aSet = a.split(" ").filter { it.isNotBlank() }.toSet()
        val bSet = b.split(" ").filter { it.isNotBlank() }.toSet()
        if (aSet.isEmpty() || bSet.isEmpty()) return 0f
        return aSet.intersect(bSet).size.toFloat() / maxOf(aSet.size, bSet.size).toFloat()
    }

    data class LiveAgentShortlist(
        val elements: List<RedactedElement>,
        val canScrollDown: Boolean,
    )

    private fun isNavigationAnchor(el: RedactedElement): Boolean {
        val text = (el.text ?: "").lowercase()
        val desc = (el.contentDesc ?: "").lowercase()
        val vid = (el.viewId ?: "").lowercase()
        val combined = "$text $desc $vid"
        if ("search" in combined || "find" in combined || "magnify" in combined) return true
        if ("more options" in combined || "overflow" in combined || "three dots" in combined ||
            "menu" in combined
        ) {
            return true
        }
        if ("navigate up" in combined || "back" in combined || "close" in combined ||
            (el.region == "top_left" && el.clickable)
        ) {
            return true
        }
        if ("tab" in vid || "bottom_nav" in vid ||
            ((el.region == "top_center" || el.region == "bottom_center") &&
                el.clickable && text.length in 2..18)
        ) {
            return true
        }
        return false
    }

    /**
     * Shortlist redacted elements to [maxElements] (default 25) for the backend Live Agent:
     * always keep search, tabs, overflow/more, and back/up controls, then prioritize visible
     * clickable and labeled items, preserving original screen order.
     */
    fun shortlistForLiveAgent(
        elements: List<RedactedElement>,
        maxElements: Int = 25,
    ): LiveAgentShortlist {
        val canScrollDown = elements.any { it.scrollable || it.role == "scroll_view" }
        if (elements.size <= maxElements) {
            return LiveAgentShortlist(elements = elements, canScrollDown = canScrollDown)
        }

        val anchorIndices = LinkedHashSet<Int>()
        for (i in elements.indices) {
            if (isNavigationAnchor(elements[i])) {
                anchorIndices.add(i)
            }
        }

        val scoredOther = elements.indices
            .filter { it !in anchorIndices }
            .sortedWith(
                compareByDescending<Int> { idx ->
                    val el = elements[idx]
                    val hasLabel = !el.text.isNullOrBlank() || !el.contentDesc.isNullOrBlank()
                    val score = (if (el.visible) 10 else 0) +
                        (if (el.clickable || el.clickableAncestorId != null) 6 else 0) +
                        (if (hasLabel) 4 else 0)
                    score
                }.thenBy { it }
            )

        val kept = LinkedHashSet<Int>()
        for (idx in anchorIndices) {
            if (kept.size < maxElements) kept.add(idx)
        }
        for (idx in scoredOther) {
            if (kept.size >= maxElements) break
            kept.add(idx)
        }

        val shortlisted = kept.sorted().map { elements[it] }
        return LiveAgentShortlist(elements = shortlisted, canScrollDown = canScrollDown)
    }
}
