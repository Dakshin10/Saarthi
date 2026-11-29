package ai.saarthi.resolve

import ai.saarthi.screen.RedactedSnapshot

/**
 * PostconditionEvaluator (P11, 04 §5) — device-side verification of all 4 Postcondition variants.
 * Semantics match backend/app/agent/nodes/verify.py and backend/tests/fixtures/postconditions.json.
 */
object PostconditionEvaluator {

    sealed class Postcondition {
        abstract val packageName: String?

        data class AnyOfLabels(
            val anyOfLabels: List<String>,
            override val packageName: String? = null,
        ) : Postcondition()

        data class ElementState(
            val labelAny: List<String>,
            val role: String? = null,
            val checked: Boolean? = null,
            override val packageName: String? = null,
        ) : Postcondition()

        data class RowSubtitle(
            val rowLabelAny: List<String>,
            val subtitleAny: List<String>,
            override val packageName: String? = null,
        ) : Postcondition()

        data class PackageOnly(
            override val packageName: String,
        ) : Postcondition()
    }

    fun evaluate(postcondition: Postcondition, snapshot: RedactedSnapshot): Boolean {
        val pkg = postcondition.packageName
        if (pkg != null && snapshot.packageName != pkg) return false

        return when (postcondition) {
            is Postcondition.PackageOnly -> snapshot.packageName == postcondition.packageName

            is Postcondition.AnyOfLabels -> {
                val wanted = postcondition.anyOfLabels.map { it.trim().lowercase() }.toSet()
                snapshot.elements.any { el ->
                    el.text?.trim()?.lowercase() in wanted ||
                        el.contentDesc?.trim()?.lowercase() in wanted
                }
            }

            is Postcondition.ElementState -> {
                val wanted = postcondition.labelAny.map { it.trim().lowercase() }.toSet()
                snapshot.elements.any { el ->
                    val label = (el.text ?: el.contentDesc ?: "").trim().lowercase()
                    label in wanted &&
                        (postcondition.role == null || el.role == postcondition.role) &&
                        (postcondition.checked == null || el.checked == postcondition.checked)
                }
            }

            is Postcondition.RowSubtitle -> {
                val rowLabels = postcondition.rowLabelAny.map { it.trim().lowercase() }
                val subLabels = postcondition.subtitleAny.map { it.trim().lowercase() }
                var hasRow = false
                var hasSub = false
                for (el in snapshot.elements) {
                    val txt = (el.text ?: el.contentDesc ?: "").trim().lowercase()
                    if (rowLabels.any { it in txt }) hasRow = true
                    if (subLabels.any { it in txt }) hasSub = true
                }
                hasRow && hasSub
            }
        }
    }
}
