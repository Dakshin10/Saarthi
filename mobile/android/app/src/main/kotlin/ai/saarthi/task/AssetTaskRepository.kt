/*
 * Portions adapted from ScreenSaathi (TaskRepository.kt).
 *
 * MIT License
 *
 * Copyright (c) 2026 Nitish R.G.
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
package ai.saarthi.task

import ai.saarthi.accessibility.SaarthiAccessibilityService.GuidedStepSpec
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Loads offline recipes generated from backend/app/recipes/ under assets/recipes/
 * and matches user utterances across scripts (Unicode letter/digit tokenization).
 */
class AssetTaskRepository private constructor(val recipes: List<OfflineRecipe>) {

    data class OfflineRecipe(
        val recipeId: String,
        val version: String,
        val appPackage: String,
        val intentKeywords: List<String>,
        val steps: List<GuidedStepSpec>,
    ) {
        fun stepsAsJson(): String {
            val arr = JSONArray()
            for (s in steps) {
                arr.put(
                    JSONObject().apply {
                        put("stepId", s.stepId)
                        put("caption", s.caption)
                        put("speechText", s.speechText)
                        put("labels", JSONArray(s.labels))
                        put("viewIdHints", JSONArray(s.viewIdHints))
                        put("roles", JSONArray(s.roles))
                        put("regionHint", s.regionHint)
                        put("expectedPackage", s.expectedPackage)
                    }
                )
            }
            return arr.toString()
        }
    }

    fun byId(id: String): OfflineRecipe? = recipes.firstOrNull { it.recipeId == id }

    fun matchByUtterance(transcript: String): OfflineRecipe? {
        val words = normalizeTokens(transcript)
        if (words.isEmpty()) return null
        val lower = transcript.lowercase()
        var best: OfflineRecipe? = null
        var bestScore = 0
        for (recipe in recipes) {
            val phraseScore = recipe.intentKeywords
                .filter { it.isNotBlank() && lower.contains(it.lowercase()) }
                .sumOf { it.length }
            val wordScore = recipe.intentKeywords
                .maxOfOrNull { kw -> words.count { it in normalizeTokens(kw) } } ?: 0
            val total = phraseScore + wordScore * 10
            if (total > bestScore) {
                bestScore = total
                best = recipe
            }
        }
        return best
    }

    companion object {
        private const val DIR = "recipes"
        private const val MIN_WORD_LENGTH = 3

        fun of(recipes: List<OfflineRecipe>): AssetTaskRepository = AssetTaskRepository(recipes)

        fun parse(json: JSONObject): OfflineRecipe {
            val keywordsArr = json.optJSONArray("intentKeywords") ?: JSONArray()
            val keywords = (0 until keywordsArr.length()).mapNotNull {
                keywordsArr.optString(it, "").takeIf { s -> s.isNotBlank() }
            }
            val stepsArr = json.optJSONArray("steps") ?: JSONArray()
            val steps = (0 until stepsArr.length()).map { i ->
                val obj = stepsArr.getJSONObject(i)
                GuidedStepSpec(
                    stepId = if (obj.isNull("stepId")) null else obj.optString("stepId", "").takeIf { it.isNotEmpty() },
                    caption = obj.optString("caption", "Tap here"),
                    speechText = obj.optString("speechText", "Tap here"),
                    labels = toList(obj.optJSONArray("labels")),
                    viewIdHints = toList(obj.optJSONArray("viewIdHints")),
                    roles = toList(obj.optJSONArray("roles")),
                    regionHint = if (obj.isNull("regionHint")) null else obj.optString("regionHint", "").takeIf { it.isNotEmpty() },
                    expectedPackage = if (obj.isNull("expectedPackage")) null else obj.optString("expectedPackage", "").takeIf { it.isNotEmpty() },
                )
            }
            return OfflineRecipe(
                recipeId = json.getString("recipeId"),
                version = json.optString("version", "1.0"),
                appPackage = json.getString("appPackage"),
                intentKeywords = keywords,
                steps = steps,
            )
        }

        fun load(context: Context): AssetTaskRepository {
            val out = mutableListOf<OfflineRecipe>()
            val am = context.assets
            val files = runCatching {
                am.list(DIR)?.filter { it.endsWith(".json") } ?: emptyList()
            }.getOrDefault(emptyList())
            for (name in files) {
                runCatching {
                    val raw = am.open("$DIR/$name").bufferedReader().use { it.readText() }
                    out.add(parse(JSONObject(raw)))
                }
            }
            return AssetTaskRepository(out)
        }

        private fun toList(arr: JSONArray?): List<String> {
            if (arr == null) return emptyList()
            return (0 until arr.length()).mapNotNull { arr.optString(it, "").takeIf { s -> s.isNotEmpty() } }
        }

        private fun normalizeTokens(s: String): Set<String> =
            s.lowercase()
                .map { if (it.isLetterOrDigit()) it else ' ' }
                .joinToString("")
                .split(' ')
                .filter { it.length >= MIN_WORD_LENGTH }
                .toSet()
    }
}
