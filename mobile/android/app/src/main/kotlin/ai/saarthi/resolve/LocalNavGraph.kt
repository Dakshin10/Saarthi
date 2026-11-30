package ai.saarthi.resolve

import ai.saarthi.net.model.NavGraphEdgeDto
import ai.saarthi.net.model.NavGraphNodeDto
import ai.saarthi.net.model.NavGraphSubsetDto
import ai.saarthi.net.model.ScreenSpecDto
import ai.saarthi.screen.ScreenSnapshot
import ai.saarthi.screen.SignatureScorer

/**
 * On-device view of the cached nav graph subset (Guidance Engine v2, Phase 5): locate the
 * current screen, find a forward route back onto the plan, and measure how many Back presses
 * it would take instead. Pure; no network.
 */
class LocalNavGraph(private val graph: NavGraphSubsetDto) {

    private val nodesBySig = graph.nodes.associateBy { it.signature }
    private val outgoing = graph.edges.groupBy { it.fromSignature }
    private val incoming = graph.edges.groupBy { it.toSignature }

    val isEmpty: Boolean get() = graph.nodes.isEmpty()

    /** Best confidently matching node (informative specs only), else null. */
    fun locate(snap: ScreenSnapshot): NavGraphNodeDto? =
        graph.nodes.asSequence()
            .map { it to SignatureScorer.score(it.screenSpec, snap) }
            .filter { (_, r) -> r.informative && r.band == SignatureScorer.Band.MATCH }
            .maxByOrNull { (_, r) -> r.score }
            ?.first

    /** Graph node that represents a step's pre-screen, by title/anchor overlap of the two specs. */
    fun nodeForSpec(spec: ScreenSpecDto?): NavGraphNodeDto? {
        if (spec == null) return null
        return graph.nodes
            .map { it to specSimilarity(spec, it.screenSpec) }
            .filter { (_, s) -> s > 0 }
            .maxByOrNull { (_, s) -> s }
            ?.first
    }

    /** Fewest-edges route; null if unreachable. Empty list when already there. */
    fun shortestPath(fromSig: String, toSig: String): List<NavGraphEdgeDto>? {
        if (fromSig == toSig) return emptyList()
        val prev = HashMap<String, NavGraphEdgeDto>()
        val queue = ArrayDeque<String>().apply { addLast(fromSig) }
        val seen = hashSetOf(fromSig)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            for (e in outgoing[cur].orEmpty()) {
                if (!seen.add(e.toSignature)) continue
                prev[e.toSignature] = e
                if (e.toSignature == toSig) return unwind(prev, fromSig, toSig)
                queue.addLast(e.toSignature)
            }
        }
        return null
    }

    /** Back presses from [fromSig] until reaching any of [pathSigs] (walks edges in reverse). */
    fun backDistance(fromSig: String, pathSigs: Set<String>): Int? {
        if (fromSig in pathSigs) return 0
        val queue = ArrayDeque<Pair<String, Int>>().apply { addLast(fromSig to 0) }
        val seen = hashSetOf(fromSig)
        while (queue.isNotEmpty()) {
            val (cur, d) = queue.removeFirst()
            for (e in incoming[cur].orEmpty()) {
                val parent = e.fromSignature
                if (!seen.add(parent)) continue
                if (parent in pathSigs) return d + 1
                queue.addLast(parent to d + 1)
            }
        }
        return null
    }

    fun node(sig: String): NavGraphNodeDto? = nodesBySig[sig]

    private fun unwind(prev: Map<String, NavGraphEdgeDto>, from: String, to: String): List<NavGraphEdgeDto> {
        val out = ArrayList<NavGraphEdgeDto>()
        var cur = to
        while (cur != from) {
            val e = prev[cur] ?: break
            out.add(e)
            cur = e.fromSignature
        }
        return out.reversed()
    }

    private fun specSimilarity(a: ScreenSpecDto, b: ScreenSpecDto): Int {
        if (a.packageName != null && b.packageName != null && a.packageName != b.packageName) return 0
        var s = 0
        if (a.titleAny.isNotEmpty() && b.titleAny.isNotEmpty() && SignatureScorer.labelMatches(a.titleAny, b.titleAny)) s += 2
        val aTexts = a.mustHave.flatMap { it.textAny + it.descAny }
        val bTexts = b.mustHave.flatMap { it.textAny + it.descAny }
        if (aTexts.isNotEmpty() && bTexts.isNotEmpty() && SignatureScorer.labelMatches(aTexts, bTexts)) s += 1
        val aIds = a.mustHave.mapNotNull { it.resourceId }.toSet()
        if (aIds.isNotEmpty() && b.mustHave.any { it.resourceId in aIds }) s += 1
        return s
    }
}
