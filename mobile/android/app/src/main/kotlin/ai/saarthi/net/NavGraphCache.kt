package ai.saarthi.net

import ai.saarthi.net.model.NavGraphSubsetDto

/**
 * Process-lifetime cache of per-app navigation graph subsets used for on-device rerouting.
 * Fetched once per package per session start; guidance must keep working when absent.
 */
class NavGraphCache(
    private val clock: () -> Long = System::currentTimeMillis,
    private val ttlMs: Long = DEFAULT_TTL_MS,
) {
    private data class Entry(val graph: NavGraphSubsetDto, val storedAtMs: Long)

    private val entries = HashMap<String, Entry>()

    @Synchronized
    fun get(packageName: String): NavGraphSubsetDto? {
        val entry = entries[packageName] ?: return null
        if (clock() - entry.storedAtMs > ttlMs) {
            entries.remove(packageName)
            return null
        }
        return entry.graph
    }

    /** Empty graphs are not cached, so a later session can retry once the backend has data. */
    @Synchronized
    fun put(packageName: String, graph: NavGraphSubsetDto) {
        if (graph.nodes.isEmpty()) return
        entries[packageName] = Entry(graph, clock())
    }

    companion object {
        const val DEFAULT_TTL_MS = 6 * 60 * 60 * 1000L
    }
}
