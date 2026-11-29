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

    fun resolve(spec: TargetSpecDto, snapshot: RedactedSnapshot): ResolveResult {
        if (spec.packageName != null && snapshot.packageName != spec.packageName) {
            return ResolveResult(Status.NOT_FOUND, reason = "package_mismatch")
        }

        val scored = snapshot.elements
            .filter { it.visible }
            .map { el -> ScoredCandidate(el, scoreElement(spec, el)) }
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

    private fun scoreElement(spec: TargetSpecDto, el: RedactedElement): Float {
        var score = 0f
        val labelsNorm = spec.labels.map { normalizeText(it) }.filter { it.isNotEmpty() }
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
        score += labelScore

        if (el.viewId != null && spec.viewIdHints.any { hint -> el.viewId.contains(hint, ignoreCase = true) }) {
            score += 0.25f
        }
        if (spec.roles.isNotEmpty() && el.role in spec.roles) {
            score += 0.10f
        }
        if (spec.regionHint != null && el.region == spec.regionHint) {
            score += 0.10f
        }
        if (el.clickable || el.clickableAncestorId != null) {
            score += 0.10f
        }
        return score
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
