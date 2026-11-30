package ai.saarthi.screen

import ai.saarthi.net.model.NodeMatcherDto
import ai.saarthi.net.model.ScreenSpecDto
import ai.saarthi.net.model.WindowKind
import ai.saarthi.resolve.GuidanceConfig
import ai.saarthi.resolve.StepResolver

/**
 * Scores how well a [ScreenSnapshot] matches a [ScreenSpecDto] (Guidance Engine v2, Phase 2).
 *
 * - Package is a hard gate (mismatch = 0).
 * - Weighted components are normalized over the components the spec actually specifies, so a
 *   title-less screen spec is not punished for having no title.
 * - The structural fingerprint ignores text, so chat lists, timestamps and ads don't change it.
 */
object SignatureScorer {

    enum class Band { MATCH, AMBIGUOUS, MISMATCH }

    data class ScoreResult(
        val score: Float,
        val band: Band,
        /** Component name -> raw score in [0, 1] (and "must_not_have" -> penalty applied). */
        val breakdown: Map<String, Float>,
        /** False when the spec only pins the package/window kind and cannot tell screens apart. */
        val informative: Boolean,
    ) {
        companion object {
            val ZERO = ScoreResult(0f, Band.MISMATCH, mapOf("package" to 0f), informative = true)
        }
    }

    fun score(spec: ScreenSpecDto, snap: ScreenSnapshot): ScoreResult {
        val pkg = spec.packageName
        if (pkg != null && !packageMatches(snap.packageName, pkg)) return ScoreResult.ZERO

        val breakdown = LinkedHashMap<String, Float>()
        var weighted = 0f
        var totalWeight = 0f
        fun add(name: String, weight: Float, value: Float) {
            breakdown[name] = value
            weighted += weight * value
            totalWeight += weight
        }

        if (spec.windowKind != WindowKind.ANY) {
            add("window_kind", GuidanceConfig.WEIGHT_WINDOW_KIND, if (snap.topWindowKind == spec.windowKind) 1f else 0f)
        }
        if (spec.titleAny.isNotEmpty()) {
            add("title", GuidanceConfig.WEIGHT_TITLE, if (titleMatches(spec.titleAny, snap)) 1f else 0f)
        }
        if (spec.mustHave.isNotEmpty()) {
            val hit = spec.mustHave.count { m -> matcherSatisfied(m, snap) }
            add("must_have", GuidanceConfig.WEIGHT_MUST_HAVE, hit.toFloat() / spec.mustHave.size)
        }
        if (spec.fingerprint.isNotEmpty()) {
            add("fingerprint", GuidanceConfig.WEIGHT_FINGERPRINT, jaccard(spec.fingerprint.toSet(), snap.interactiveFingerprint()))
        }
        val activity = spec.activityHint
        if (!activity.isNullOrBlank()) {
            val act = snap.activityClass.orEmpty()
            add("activity_hint", GuidanceConfig.WEIGHT_ACTIVITY_HINT, if (act.isNotEmpty() && (act.endsWith(activity) || activity.endsWith(act))) 1f else 0f)
        }

        val discriminative = breakdown.keys.any { it != "window_kind" }
        var score = if (totalWeight > 0f) weighted / totalWeight else 1f
        if (spec.mustNotHave.isNotEmpty()) {
            val bad = spec.mustNotHave.count { m -> snap.appNodes().any { nodeMatches(m, it) } }
            val penalty = GuidanceConfig.PENALTY_MUST_NOT_HAVE * bad / spec.mustNotHave.size
            breakdown["must_not_have"] = penalty
            score -= penalty
        }
        score = score.coerceIn(0f, 1f)
        val matchAt = spec.minScore ?: GuidanceConfig.SIGNATURE_MATCH_THRESHOLD
        return ScoreResult(score, bandOf(score, matchAt), breakdown, informative = discriminative || spec.mustNotHave.isNotEmpty())
    }

    /**
     * A matcher is satisfied by one node, or (for toggles) by a label node plus a checkable node in
     * the same row: real Settings rows put the text on a TextView and the state on an unlabeled Switch.
     */
    fun matcherSatisfied(m: NodeMatcherDto, snap: ScreenSnapshot): Boolean {
        val nodes = snap.appNodes()
        if (nodes.any { nodeMatches(m, it) }) return true
        val wantsState = m.role != null || m.checked != null
        val hasLabel = m.textAny.isNotEmpty() || m.descAny.isNotEmpty()
        if (!wantsState || !hasLabel) return false
        val labelPart = m.copy(role = null, checked = null, classAny = emptyList(), enabled = null)
        val statePart = NodeMatcherDto(role = m.role, checked = m.checked, classAny = m.classAny, enabled = m.enabled)
        val labels = nodes.filter { nodeMatches(labelPart, it) }
        val states = nodes.filter { it.checked != null && nodeMatches(statePart, it) }
        return labels.any { l -> states.any { t -> sameRow(l, t) } }
    }

    /** Same list row: shared clickable ancestor or parent, or vertically overlapping bounds. */
    fun sameRow(a: SnapNode, b: SnapNode): Boolean =
        (a.clickableAncestorId != null && a.clickableAncestorId == b.clickableAncestorId) ||
            (a.parentId != null && a.parentId == b.parentId) ||
            a.clickableAncestorId == b.id || b.clickableAncestorId == a.id ||
            (a.boundsNorm.size >= 4 && b.boundsNorm.size >= 4 && a.boundsNorm[1] < b.boundsNorm[3] && b.boundsNorm[1] < a.boundsNorm[3])

    fun bandOf(score: Float, matchAt: Float = GuidanceConfig.SIGNATURE_MATCH_THRESHOLD): Band = when {
        score >= matchAt -> Band.MATCH
        score >= GuidanceConfig.SIGNATURE_AMBIGUOUS_THRESHOLD -> Band.AMBIGUOUS
        else -> Band.MISMATCH
    }

    /** Recipe placeholder for "the home screen", whatever launcher the phone uses. */
    const val LAUNCHER_PLACEHOLDER = "com.android.launcher"

    /** The device's real home/launcher packages (resolved from the HOME intent by the service). */
    @Volatile
    var launcherPackages: Set<String> = emptySet()

    fun packageMatches(actual: String, expected: String): Boolean {
        if (actual == expected || (expected.isNotEmpty() && actual.startsWith("$expected."))) return true
        if (ai.saarthi.resolve.PostconditionEvaluator.matchesPackage(actual, expected)) return true
        if (expected == LAUNCHER_PLACEHOLDER) {
            return actual in launcherPackages || "launcher" in actual || actual.endsWith(".home")
        }
        return false
    }

    fun nodeMatches(m: NodeMatcherDto, n: SnapNode): Boolean {
        if (!n.visible) return false
        var specified = false
        m.resourceId?.let { rid ->
            specified = true
            val actual = n.resourceId ?: return false
            if (!(actual == rid || actual.endsWith(":id/${rid.substringAfter(":id/")}"))) return false
        }
        if (m.textAny.isNotEmpty()) {
            specified = true
            if (!labelMatches(m.textAny, listOfNotNull(n.text, n.desc))) return false
        }
        if (m.descAny.isNotEmpty()) {
            specified = true
            if (!labelMatches(m.descAny, listOfNotNull(n.desc))) return false
        }
        if (m.classAny.isNotEmpty()) {
            specified = true
            val cls = n.className.orEmpty()
            if (m.classAny.none { c -> cls == c || cls.endsWith(".$c") || cls.endsWith(c) }) return false
        }
        m.role?.let { specified = true; if (n.role != it) return false }
        m.checked?.let { specified = true; if (n.checked != it) return false }
        m.enabled?.let { specified = true; if (n.enabled != it) return false }
        return specified
    }

    fun labelMatches(wanted: List<String>, actual: List<String>): Boolean {
        val w = wanted.map { StepResolver.normalizeForLocaleMatch(it) }.filter { it.isNotEmpty() }
        val a = actual.map { StepResolver.normalizeForLocaleMatch(it) }.filter { it.isNotEmpty() }
        return a.any { x -> w.any { y -> x == y || containsWord(x, y) } }
    }

    private fun titleMatches(titles: List<String>, snap: ScreenSnapshot): Boolean {
        val candidates = snap.titleTexts
        if (candidates.isEmpty()) return false
        return labelMatches(titles, candidates)
    }

    private fun containsWord(haystack: String, needle: String): Boolean {
        if (needle.length < 2 || needle.length > haystack.length) return false
        return Regex("(?<![\\p{L}\\p{N}])${Regex.escape(needle)}(?![\\p{L}\\p{N}])").containsMatchIn(haystack)
    }

    fun jaccard(a: Set<String>, b: Set<String>): Float {
        if (a.isEmpty() && b.isEmpty()) return 1f
        if (a.isEmpty() || b.isEmpty()) return 0f
        val inter = a.count { it in b }
        return inter.toFloat() / (a.size + b.size - inter).toFloat()
    }
}
