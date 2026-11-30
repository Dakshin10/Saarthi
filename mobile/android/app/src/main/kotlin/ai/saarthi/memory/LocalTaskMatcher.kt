package ai.saarthi.memory

import kotlin.math.sqrt

data class MatchedOfflineTask(
    val packageName: String,
    val taskId: String,
    val goal: String,
    val score: Float,
    val steps: List<PackStep>,
)

/**
 * Offline hybrid matcher using 256-dim int8 cosine similarity + multi-script token overlap.
 */
object LocalTaskMatcher {

    private val SPLIT_RE = Regex("[^\\p{L}\\p{N}]+")

    fun tokenize(text: String): List<String> =
        text.trim().lowercase().split(SPLIT_RE).filter { it.isNotBlank() }

    fun cosineInt8(a: IntArray, b: IntArray): Float {
        val len = minOf(a.size, b.size)
        if (len == 0) return 0f
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in 0 until len) {
            val va = a[i].toDouble()
            val vb = b[i].toDouble()
            dot += va * vb
            normA += va * va
            normB += vb * vb
        }
        if (normA <= 1e-9 || normB <= 1e-9) return 0f
        return (dot / (sqrt(normA) * sqrt(normB))).toFloat().coerceIn(-1f, 1f)
    }

    private fun lexicalScore(query: String, phrases: List<String>, goal: String): Float {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return 0f
        val qTokens = tokenize(q).toSet()
        if (qTokens.isEmpty()) return 0f

        var best = 0f
        for (raw in phrases + goal) {
            val d = raw.trim().lowercase()
            if (d.isEmpty()) continue
            if (q == d) return 1f
            if (q in d || d in q) {
                val ratio = minOf(q.length, d.length).toFloat() / maxOf(q.length, d.length).toFloat()
                best = maxOf(best, 0.72f + 0.25f * ratio)
            }
            val dTokens = tokenize(d).toSet()
            if (dTokens.isNotEmpty()) {
                val overlap = qTokens.intersect(dTokens).size
                if (overlap > 0) {
                    val jaccard = overlap.toFloat() / qTokens.union(dTokens).size.toFloat()
                    val qRec = overlap.toFloat() / qTokens.size.toFloat()
                    val dRec = overlap.toFloat() / dTokens.size.toFloat()
                    var score = 0.35f * jaccard + 0.35f * qRec + 0.30f * dRec
                    if (qTokens.containsAll(dTokens)) score = maxOf(score, 0.70f)
                    best = maxOf(best, score)
                }
            }
        }
        return best.coerceIn(0f, 1f)
    }

    private val QUESTION_OR_CHAT_RE = Regex(
        "(^\\s*(is|are|what|why|how\\s+does|how\\s+do|should|hello|hi|vanakkam|namaste|thank|thanks)\\b|\\bvs\\b|\\bsafe-?aa\\b|\\bkya\\b|\\?$|என்றால் என்ன|பாதுகாப்பானதா|सुरक्षित|नमस्ते|வணக்கம்)",
        RegexOption.IGNORE_CASE,
    )

    internal fun extractDirection(text: String): String? {
        val l = text.lowercase()
        return when {
            Regex("\\b(turn off|switch off|disable|off|bandh?|nirutth\\w*)\\b|अணை|நிறுத்து|बंद").containsMatchIn(l) -> "off"
            Regex("\\b(turn on|switch on|enable|chalu|aana|on)\\b|ஆன்|இயக்க|चालू").containsMatchIn(l) -> "on"
            Regex("\\b(decrease|smaller|reduce|chota|kammi|kam|chinna)\\b|சிறித|कम|छोटा").containsMatchIn(l) -> "decrease"
            Regex("\\b(increase|larger|bigger|bada|perusa)\\b|பெரித|बड़ा").containsMatchIn(l) -> "increase"
            else -> null
        }
    }

    fun match(
        query: String,
        packs: List<OfflineMemoryPack>,
        targetPackage: String? = null,
        language: String = "en",
        queryVecInt8: IntArray? = null,
        minScore: Float = 0.40f,
    ): MatchedOfflineTask? {
        if (query.isBlank() || packs.isEmpty()) return null
        if (QUESTION_OR_CHAT_RE.containsMatchIn(query.trim())) return null
        val reqDir = extractDirection(query)
        val filtered = if (!targetPackage.isNullOrBlank()) {
            packs.filter { it.packageName == targetPackage }
        } else {
            packs
        }
        val langKey = when {
            language.startsWith("ta") -> "ta"
            language.startsWith("hi") -> "hi"
            else -> "en"
        }

        var bestMatch: MatchedOfflineTask? = null
        for (pack in filtered) {
            for (task in pack.tasks) {
                val candDir = extractDirection("${task.taskId} ${task.goal}")
                if (reqDir != null && candDir != null && reqDir != candDir) continue
                val primary = task.descriptionsByLang[langKey].orEmpty()
                val romanTa = task.descriptionsByLang["ta_roman"].orEmpty()
                val romanHi = task.descriptionsByLang["hi_roman"].orEmpty()
                val allPhrases = (primary + romanTa + romanHi + task.descriptionsByLang["en"].orEmpty()).distinct()
                val lex = lexicalScore(query, allPhrases, task.goal)
                val cos = if (queryVecInt8 != null && task.embQ8.isNotEmpty()) {
                    maxOf(0f, cosineInt8(queryVecInt8, task.embQ8))
                } else {
                    0f
                }
                val combined = if (queryVecInt8 != null && task.embQ8.isNotEmpty()) {
                    maxOf(lex * 0.90f, cos * 0.70f + lex * 0.30f)
                } else {
                    lex
                }
                if (combined >= minScore && (bestMatch == null || combined > bestMatch.score)) {
                    bestMatch = MatchedOfflineTask(
                        packageName = pack.packageName,
                        taskId = task.taskId,
                        goal = task.goal,
                        score = combined,
                        steps = task.steps,
                    )
                }
            }
        }
        return bestMatch
    }
}
