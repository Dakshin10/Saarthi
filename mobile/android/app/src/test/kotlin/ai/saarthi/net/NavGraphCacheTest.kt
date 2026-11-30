package ai.saarthi.net

import ai.saarthi.net.model.NavGraphNodeDto
import ai.saarthi.net.model.NavGraphSubsetDto
import ai.saarthi.net.model.ScreenSpecDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NavGraphCacheTest {

    private var now = 0L
    private val cache = NavGraphCache(clock = { now }, ttlMs = 1_000L)

    private fun graph(nodes: Int) = NavGraphSubsetDto(
        packageName = "com.whatsapp",
        nodes = (0 until nodes).map { NavGraphNodeDto(signature = "s$it", screenSpec = ScreenSpecDto(packageName = "com.whatsapp")) },
    )

    @Test
    fun `returns cached graph within ttl and evicts after`() {
        val g = graph(2)
        cache.put("com.whatsapp", g)
        now = 999L
        assertEquals(g, cache.get("com.whatsapp"))
        now = 1_001L
        assertNull(cache.get("com.whatsapp"))
    }

    @Test
    fun `empty graph is not cached so a later session can retry`() {
        cache.put("com.whatsapp", graph(0))
        assertNull(cache.get("com.whatsapp"))
    }
}
