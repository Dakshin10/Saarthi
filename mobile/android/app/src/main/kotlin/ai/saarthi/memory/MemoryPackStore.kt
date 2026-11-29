package ai.saarthi.memory

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class PackStep(
    val caption: String,
    val speech: String,
    val targetLabel: String,
)

data class PackTask(
    val taskId: String,
    val goal: String,
    val descriptionsByLang: Map<String, List<String>>,
    val steps: List<PackStep>,
    val embQ8: IntArray,
)

data class OfflineMemoryPack(
    val packageName: String,
    val etag: String,
    val embeddingDim: Int,
    val tasks: List<PackTask>,
)

/**
 * Disk-backed per-app offline Memory Pack cache with ETag & daily Wi-Fi refresh scheduling.
 */
class MemoryPackStore(private val packsDir: File) {

    init {
        if (!packsDir.exists()) {
            packsDir.mkdirs()
        }
    }

    private fun safeName(packageName: String): String =
        packageName.replace(Regex("[^a-zA-Z0-9._-]"), "_")

    private fun packFile(packageName: String): File =
        File(packsDir, "${safeName(packageName)}.json")

    private fun etagFile(packageName: String): File =
        File(packsDir, "${safeName(packageName)}.etag")

    private fun syncTimeFile(packageName: String): File =
        File(packsDir, "${safeName(packageName)}.sync")

    fun getEtag(packageName: String): String? {
        val f = etagFile(packageName)
        return if (f.exists()) f.readText(Charsets.UTF_8).trim().ifEmpty { null } else null
    }

    fun shouldSyncToday(
        packageName: String,
        nowMs: Long = System.currentTimeMillis(),
        isWifi: Boolean = true,
    ): Boolean {
        if (!isWifi) return false
        if (!packFile(packageName).exists()) return true
        val tf = syncTimeFile(packageName)
        val lastSync = if (tf.exists()) tf.readText(Charsets.UTF_8).trim().toLongOrNull() ?: 0L else 0L
        return (nowMs - lastSync) >= ONE_DAY_MS
    }

    fun markSynced(packageName: String, nowMs: Long = System.currentTimeMillis()) {
        syncTimeFile(packageName).writeText(nowMs.toString(), Charsets.UTF_8)
    }

    fun savePack(
        packageName: String,
        jsonText: String,
        etag: String?,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val bytes = jsonText.toByteArray(Charsets.UTF_8)
        if (bytes.size >= MAX_PACK_BYTES) return false
        packFile(packageName).writeBytes(bytes)
        if (!etag.isNullOrBlank()) {
            etagFile(packageName).writeText(etag.trim(), Charsets.UTF_8)
        }
        markSynced(packageName, nowMs)
        return true
    }

    fun loadPack(packageName: String): OfflineMemoryPack? {
        val f = packFile(packageName)
        if (!f.exists()) return null
        return parsePackJson(f.readText(Charsets.UTF_8))
    }

    fun loadAllPacks(): List<OfflineMemoryPack> {
        val files = packsDir.listFiles { file -> file.extension == "json" } ?: return emptyList()
        return files.mapNotNull { runCatching { parsePackJson(it.readText(Charsets.UTF_8)) }.getOrNull() }
    }

    companion object {
        const val MAX_PACK_BYTES = 300 * 1024
        const val ONE_DAY_MS = 24L * 60L * 60L * 1000L

        fun parsePackJson(raw: String): OfflineMemoryPack? {
            val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return null
            val pkg = obj.optString("package", "").trim()
            if (pkg.isEmpty()) return null
            val etag = obj.optString("etag", "")
            val dim = obj.optInt("embedding_dim", 256)
            val tasksArr = obj.optJSONArray("tasks") ?: JSONArray()
            val tasks = mutableListOf<PackTask>()
            for (i in 0 until tasksArr.length()) {
                val t = tasksArr.optJSONObject(i) ?: continue
                val descsObj = t.optJSONObject("descriptions") ?: JSONObject()
                val descMap = mutableMapOf<String, List<String>>()
                for (lang in listOf("en", "ta", "hi", "ta_roman", "hi_roman")) {
                    val arr = descsObj.optJSONArray(lang) ?: continue
                    val list = mutableListOf<String>()
                    for (j in 0 until arr.length()) {
                        val phrase = arr.optString(j, "").trim()
                        if (phrase.isNotEmpty()) list.add(phrase)
                    }
                    descMap[lang] = list
                }
                val stepsArr = t.optJSONArray("steps") ?: JSONArray()
                val steps = mutableListOf<PackStep>()
                for (sIdx in 0 until stepsArr.length()) {
                    val s = stepsArr.optJSONObject(sIdx) ?: continue
                    steps.add(
                        PackStep(
                            caption = s.optString("caption", "Next step"),
                            speech = s.optString("speech", s.optString("caption", "Next step")),
                            targetLabel = s.optString("target_label", ""),
                        )
                    )
                }
                val embArr = t.optJSONArray("emb_q8") ?: JSONArray()
                val emb = IntArray(embArr.length()) { idx -> embArr.optInt(idx, 0) }
                tasks.add(
                    PackTask(
                        taskId = t.optString("task_id", "task_$i"),
                        goal = t.optString("goal", ""),
                        descriptionsByLang = descMap,
                        steps = steps,
                        embQ8 = emb,
                    )
                )
            }
            return OfflineMemoryPack(
                packageName = pkg,
                etag = etag,
                embeddingDim = dim,
                tasks = tasks,
            )
        }
    }
}
