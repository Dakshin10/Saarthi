package ai.saarthi.resolve

import ai.saarthi.net.model.TargetSpecDto
import ai.saarthi.screen.RedactedElement
import ai.saarthi.screen.RedactedSnapshot

/**
 * StepResolver — fast-path on-device matcher (P11, 01 §6).
 *
 * Scoring weights:
 *   exact text/desc match          0.45
 *   fuzzy/contains match           0.35 (token ratio>=0.85 or contains)
 *   viewId contains hint           0.25
 *   role matches                   0.10
 *   bounds in region_hint          0.10
 *   node is clickable              0.10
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

    fun resolve(spec: TargetSpecDto, snapshot: RedactedSnapshot): ResolveResult {
        if (spec.packageName != null && snapshot.packageName != spec.packageName) {
            return ResolveResult(Status.NOT_FOUND, reason = "package_mismatch")
        }

        val scored = snapshot.elements
            .filter { it.visible }
            .map { el -> el to scoreElement(spec, el) }
            .filter { it.second > 0f }
            .sortedByDescending { it.second }

        if (scored.isEmpty()) {
            return ResolveResult(Status.NOT_FOUND, reason = "no_candidates")
        }

        val (bestEl, bestScore) = scored[0]
        val secondScore = if (scored.size > 1) scored[1].second else 0f

        // Threshold 0.55 allows a clickable exact-text element (0.45 + 0.10 = 0.55) to resolve cleanly
        // when role/viewId hints are unspecified (e.g. live Android trees).
        if (bestScore >= 0.55f && (bestScore - secondScore) >= 0.15f) {
            return ResolveResult(Status.RESOLVED, elementId = bestEl.id, score = bestScore)
        }
        if (bestScore >= 0.55f && (bestScore - secondScore) < 0.15f) {
            return ResolveResult(Status.AMBIGUOUS, score = bestScore, reason = "close_tie")
        }
        return ResolveResult(Status.NOT_FOUND, score = bestScore, reason = "below_threshold")
    }

    private fun scoreElement(spec: TargetSpecDto, el: RedactedElement): Float {
        var score = 0f
        val labelsNorm = spec.labels.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        val candidates = listOfNotNull(el.text, el.contentDesc)
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }

        if (candidates.any { it in labelsNorm }) {
            score += 0.45f
        } else if (candidates.any { c ->
                labelsNorm.any { l -> tokenRatio(c, l) >= 0.85f || containsTokenSequence(c, l) }
            }
        ) {
            score += 0.35f
        }

        if (el.viewId != null && spec.viewIdHints.any { hint -> el.viewId.contains(hint, ignoreCase = true) }) {
            score += 0.25f
        }
        if (spec.roles.isNotEmpty() && el.role in spec.roles) {
            score += 0.10f
        }
        if (spec.regionHint != null && el.region == spec.regionHint) {
            score += 0.10f
        }
        if (el.clickable) {
            score += 0.10f
        }
        return score
    }

    private fun tokenRatio(a: String, b: String): Float {
        if (a == b) return 1f
        if (a.isEmpty() || b.isEmpty()) return 0f
        val aSet = a.split(" ").toSet()
        val bSet = b.split(" ").toSet()
        return aSet.intersect(bSet).size.toFloat() / maxOf(aSet.size, bSet.size).toFloat()
    }

    /**
     * Finds a whole sequence of Unicode word tokens. This deliberately avoids `\\b`, whose
     * boundary rules are not reliable for every Indic script.
     */
    private fun containsTokenSequence(candidate: String, label: String): Boolean {
        val candidateTokens = unicodeTokens(candidate)
        val labelTokens = unicodeTokens(label)
        if (candidateTokens.isEmpty() || labelTokens.isEmpty() || labelTokens.size > candidateTokens.size) return false
        return candidateTokens.indices.any { start ->
            start + labelTokens.size <= candidateTokens.size &&
                candidateTokens.subList(start, start + labelTokens.size) == labelTokens
        }
    }

    private fun unicodeTokens(value: String): List<String> =
        Regex("[\\p{L}\\p{M}\\p{N}]+").findAll(value.lowercase()).map { it.value }.toList()
}
