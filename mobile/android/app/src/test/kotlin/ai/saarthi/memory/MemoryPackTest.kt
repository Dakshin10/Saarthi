package ai.saarthi.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.math.abs

class MemoryPackTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    @Test
    fun storeSavesLoadsTracksEtagAndRespectsDailyWifiSchedule() {
        val store = MemoryPackStore(tmpDir.newFolder("packs"))
        val json = """
            {
              "schema_version": 1,
              "package": "com.whatsapp",
              "etag": "\"abc123\"",
              "embedding_dim": 256,
              "quantization": "int8",
              "tasks": [
                {
                  "task_id": "wa.settings.chats.font_size",
                  "goal": "WhatsApp > Settings > Chats > Font size",
                  "descriptions": {
                    "en": ["increase whatsapp font size"],
                    "ta_roman": ["whatsapp-la font size perusa maathanum"],
                    "hi_roman": ["whatsapp me font bada karna hai"]
                  },
                  "steps": [
                    {"caption": "Tap More options", "speech": "Tap three dots.", "target_label": "More options"},
                    {"caption": "Tap Font size", "speech": "Tap Font size.", "target_label": "Font size"}
                  ],
                  "emb_q8": [127, 0, 0]
                }
              ]
            }
        """.trimIndent()

        assertTrue(store.shouldSyncToday("com.whatsapp", nowMs = 1_000_000L, isWifi = true))
        assertFalse(store.shouldSyncToday("com.whatsapp", nowMs = 1_000_000L, isWifi = false))

        assertTrue(store.savePack("com.whatsapp", json, "\"abc123\"", nowMs = 1_000_000L))
        assertEquals("\"abc123\"", store.getEtag("com.whatsapp"))
        assertFalse(store.shouldSyncToday("com.whatsapp", nowMs = 1_000_000L + 3600_000L, isWifi = true))
        assertTrue(store.shouldSyncToday("com.whatsapp", nowMs = 1_000_000L + MemoryPackStore.ONE_DAY_MS, isWifi = true))

        val loaded = store.loadPack("com.whatsapp")
        assertNotNull(loaded)
        assertEquals(1, loaded!!.tasks.size)
        assertEquals(2, loaded.tasks[0].steps.size)
    }

    @Test
    fun localMatcherMatchesLexicalAndInt8CosineOffline() {
        val pack = MemoryPackStore.parsePackJson(
            """
            {
              "schema_version": 1,
              "package": "com.whatsapp",
              "etag": "\"tag1\"",
              "embedding_dim": 4,
              "quantization": "int8",
              "tasks": [
                {
                  "task_id": "wa.font",
                  "goal": "Increase WhatsApp font size",
                  "descriptions": {
                    "en": ["increase whatsapp font size"],
                    "ta_roman": ["WhatsApp-la font size perusa maathanum"]
                  },
                  "steps": [
                    {"caption": "Tap Settings", "speech": "Tap Settings.", "target_label": "Settings"}
                  ],
                  "emb_q8": [120, 40, 0, 0]
                }
              ]
            }
            """.trimIndent()
        )!!

        val lexHit = LocalTaskMatcher.match(
            query = "WhatsApp-la font size perusa maathanum",
            packs = listOf(pack),
            targetPackage = "com.whatsapp",
            language = "ta_mixed",
        )
        assertNotNull(lexHit)
        assertEquals("wa.font", lexHit!!.taskId)
        assertTrue(lexHit.score >= 0.7f)

        val cos = LocalTaskMatcher.cosineInt8(intArrayOf(120, 40, 0, 0), intArrayOf(120, 40, 0, 0))
        assertTrue(abs(1.0f - cos) < 0.01f)

        // Literal intent fidelity: opposite direction & questions never match offline packs.
        assertEquals(
            null,
            LocalTaskMatcher.match(
                query = "Make WhatsApp font smaller",
                packs = listOf(pack),
                targetPackage = "com.whatsapp",
                language = "en",
            ),
        )
        assertEquals(
            null,
            LocalTaskMatcher.match(
                query = "Is WhatsApp safe?",
                packs = listOf(pack),
                targetPackage = "com.whatsapp",
                language = "en",
            ),
        )
    }
}
