package ai.saarthi.screen

import java.security.MessageDigest

/**
 * Phase 9: Structural fuzzy screen fingerprint over (role, viewId, className),
 * ignoring visible text so minor text changes or extra banners still match.
 */
object FuzzyScreenFingerprint {

    fun structuralToken(role: String?, viewId: String?, className: String? = null): String {
        val r = (role ?: "").trim().lowercase()
        val rid = (viewId ?: "").trim().lowercase()
        val cls = (className ?: "").trim().lowercase()
        val raw = "$r|$rid|$cls"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.take(6).joinToString("") { "%02x".format(it) }
    }

    fun computeTokens(elements: List<RedactedElement>): Set<String> {
        val counts = HashMap<String, Int>()
        val out = LinkedHashSet<String>()
        for (el in elements) {
            val base = structuralToken(el.role, el.viewId, null)
            val idx = counts[base] ?: 0
            counts[base] = idx + 1
            out.add("$base#$idx")
        }
        return out
    }

    fun jaccardSimilarity(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() && b.isEmpty()) return 1.0
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val inter = a.count { it in b }
        val union = a.size + b.size - inter
        return if (union == 0) 0.0 else inter.toDouble() / union.toDouble()
    }
}
