package ai.saarthi.resolve

import ai.saarthi.screen.RedactedSnapshot
import org.json.JSONArray
import org.json.JSONObject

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

    fun matchesPackage(currentPkg: String, expectedPkg: String): Boolean {
        if (currentPkg == expectedPkg) return true
        if (expectedPkg == "com.whatsapp" && currentPkg == "com.whatsapp.w4b") return true
        return false
    }

    fun fromJson(obj: JSONObject?): Postcondition? {
        if (obj == null) return null
        val pkg = obj.optString("package", "").takeIf { it.isNotEmpty() }

        val anyOfArr = obj.optJSONArray("any_of_labels")
        if (anyOfArr != null && anyOfArr.length() > 0) {
            return Postcondition.AnyOfLabels(
                anyOfLabels = jsonStringList(anyOfArr),
                packageName = pkg,
            )
        }

        val elemObj = obj.optJSONObject("element_state")
        if (elemObj != null) {
            val labels = jsonStringList(elemObj.optJSONArray("label_any"))
            if (labels.isNotEmpty()) {
                val role = elemObj.optString("role", "").takeIf { it.isNotEmpty() }
                val checked = if (elemObj.has("checked") && !elemObj.isNull("checked")) {
                    elemObj.optBoolean("checked")
                } else {
                    null
                }
                return Postcondition.ElementState(
                    labelAny = labels,
                    role = role,
                    checked = checked,
                    packageName = pkg,
                )
            }
        }

        val rowObj = obj.optJSONObject("row_subtitle")
        if (rowObj != null) {
            val rowLabels = jsonStringList(rowObj.optJSONArray("row_label_any"))
            val subLabels = jsonStringList(rowObj.optJSONArray("subtitle_any"))
            if (rowLabels.isNotEmpty() && subLabels.isNotEmpty()) {
                return Postcondition.RowSubtitle(
                    rowLabelAny = rowLabels,
                    subtitleAny = subLabels,
                    packageName = pkg,
                )
            }
        }

        if (pkg != null) {
            return Postcondition.PackageOnly(packageName = pkg)
        }
        return null
    }

    private fun jsonStringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optString(it, "").takeIf { s -> s.isNotEmpty() } }
    }

    fun evaluate(postcondition: Postcondition, snapshot: RedactedSnapshot): Boolean {
        val pkg = postcondition.packageName
        if (pkg != null && !matchesPackage(snapshot.packageName, pkg)) return false

        return when (postcondition) {
            is Postcondition.PackageOnly -> matchesPackage(snapshot.packageName, postcondition.packageName)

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
