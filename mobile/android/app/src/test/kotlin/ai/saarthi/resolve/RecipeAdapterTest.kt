package ai.saarthi.resolve

import ai.saarthi.net.model.NavGraphSubsetDto
import ai.saarthi.net.model.StepAction
import ai.saarthi.net.model.WindowKind
import ai.saarthi.net.model.optStringOrNull
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecipeAdapterTest {

    @Test
    fun `parses legacy v1 step json into v2 structure`() {
        val v1Json = """
            [
              {
                "stepId": "s1",
                "caption": "More options",
                "speechText": "Tap three dots",
                "labels": ["More options", "Menu"],
                "viewIdHints": ["menuitem_overflow"],
                "roles": ["image_button"],
                "regionHint": "top_right",
                "expectedPackage": "com.whatsapp"
              }
            ]
        """.trimIndent()
        val parsed = RecipeAdapter.parseStepsJson(v1Json)
        assertEquals(1, parsed.size)
        val step = parsed[0]
        assertEquals("s1", step.stepId)
        assertEquals(StepAction.TAP, step.action)
        assertEquals("com.whatsapp", step.expectedPackage)
        assertEquals(listOf("More options", "Menu"), step.targetSpec.labels)
        assertEquals(WindowKind.ANY, step.pre?.windowKind)
    }

    @Test
    fun `parses v2 step json with pre, instructions, context, and timeouts`() {
        val v2Json = """
            [
              {
                "step_id": "s3",
                "caption_text": "Settings",
                "speech_text": "Tap Settings",
                "instructions": {
                  "en": "Tap Settings.",
                  "ta": "அமைப்புகளைத் தட்டவும்.",
                  "hi": "सेटिंग्स दबाएँ।"
                },
                "pre": {
                  "package": "com.whatsapp",
                  "window_kind": "POPUP_MENU",
                  "must_have": [{"text_any": ["Settings"]}]
                },
                "target_spec": {
                  "resource_id": "com.whatsapp:id/title",
                  "text_any": ["Settings"],
                  "position_prior": "top_right",
                  "context": {"ancestor_class": "ListView"}
                },
                "action": "TAP",
                "expected_after": {
                  "any_of_labels": ["Chats", "Account"],
                  "package": "com.whatsapp"
                },
                "timeouts": {"settle_ms": 400, "slow_ms": 3000},
                "optional": false
              }
            ]
        """.trimIndent()
        val parsed = RecipeAdapter.parseStepsJson(v2Json)
        assertEquals(1, parsed.size)
        val step = parsed[0]
        assertEquals(WindowKind.POPUP_MENU, step.pre?.windowKind)
        assertEquals("com.whatsapp:id/title", step.targetSpec.resourceId)
        assertEquals("ListView", step.targetSpec.context?.ancestorClass)
        assertEquals(400L, step.timeouts?.settleMs)
        assertEquals(3000L, step.timeouts?.slowMs)
        assertTrue(step.instructions.containsKey("ta"))
        assertNotNull(step.expectedAfter)
    }

    @Test
    fun `parses NavGraphSubsetDto json`() {
        val raw = """
            {
              "package": "com.whatsapp",
              "version_range": "*",
              "nodes": [
                {
                  "signature": "sig_home",
                  "screen_spec": {
                    "package": "com.whatsapp",
                    "window_kind": "APPLICATION",
                    "title_any": ["WhatsApp"]
                  },
                  "breadcrumb": "WhatsApp",
                  "is_terminal": false
                }
              ],
              "edges": [
                {
                  "from_signature": "sig_home",
                  "to_signature": "sig_settings",
                  "target": {"labels": ["Settings"]},
                  "action": "TAP",
                  "instructions": {"en": "Tap Settings"},
                  "cost": 1.25
                }
              ]
            }
        """.trimIndent()
        val dto = NavGraphSubsetDto.fromJson(JSONObject(raw))
        assertEquals("com.whatsapp", dto.packageName)
        assertEquals(1, dto.nodes.size)
        assertEquals(1, dto.edges.size)
        assertEquals(1.25, dto.edges[0].cost, 0.001)
    }

    private fun recipeStepsJson(relative: String): String {
        val candidates = listOf("../../../backend/app/recipes", "../../backend/app/recipes", "backend/app/recipes")
        val dir = candidates.map(::File).first { File(it, relative).exists() }
        return JSONObject(File(dir, relative).readText()).getJSONArray("steps").toString()
    }

    @Test
    fun `in-app v2 steps never get a completion package, so the plan is not instantly complete`() {
        val steps = RecipeAdapter.parseNavigatorSteps(recipeStepsJson("settings/wifi_enable_v1.json"), "en")
        assertEquals(4, steps.size)
        assertEquals("com.android.settings", steps[0].expectedPackage) // assist OPEN_APP step
        steps.drop(1).forEach { assertNull("step ${it.stepId} must not complete on package", it.expectedPackage) }

        val action = GuidanceStepNavigator.evaluateStepCompletion(
            steps = steps,
            currentIndex = 1,
            foregroundPackage = "com.android.settings",
            previousPackage = "com.android.settings",
            snapshot = null,
            currentTargetVisible = true,
        )
        assertEquals(GuidanceStepNavigator.AdvanceAction.Stay, action)
    }

    @Test
    fun `all three migrated recipes parse with pre, post and en-ta-hi speech`() {
        listOf("whatsapp/font_size_v2.json", "settings/display_font_size_v1.json", "settings/wifi_enable_v1.json").forEach { rel ->
            val parsed = RecipeAdapter.parseStepsJson(recipeStepsJson(rel))
            assertTrue(rel, parsed.isNotEmpty())
            parsed.forEach { step ->
                assertNotNull("$rel ${step.stepId} pre", step.pre)
                assertNotNull("$rel ${step.stepId} post", step.expectedAfter)
                assertTrue("$rel ${step.stepId} langs", step.instructions.keys.containsAll(listOf("en", "ta", "hi")))
            }
            listOf("en", "ta", "hi").forEach { lang ->
                val nav = RecipeAdapter.toNavigatorStep(parsed[0], lang)
                assertEquals(parsed[0].instructions[lang], nav.speechText)
            }
        }
    }

    @Test
    fun `flutter bridge shaped step keeps legacy keys and v2 passthrough fields`() {
        val bridgeJson = """
            [{
              "stepId": "s2", "caption": "Tap Settings", "speechText": "Tap Settings",
              "labels": ["Settings"], "viewIdHints": [], "roles": [], "regionHint": null,
              "expectedPackage": null,
              "expectedAfter": {"any_of_labels": ["Chats"], "package": "com.whatsapp"},
              "pre": {"package": "com.whatsapp", "window_kind": "POPUP_MENU"},
              "target_spec": {"text_any": ["Settings", "सेटिंग्स"], "region_hint": null},
              "action": "TAP",
              "disabled_hint": {"en": "First type a name."},
              "loading_markers": [{"class_any": ["android.widget.ProgressBar"]}]
            }]
        """.trimIndent()
        val nav = RecipeAdapter.parseNavigatorSteps(bridgeJson, "hi").single()
        assertNull(nav.expectedPackage)
        assertNull(nav.regionHint)
        assertEquals(WindowKind.POPUP_MENU, nav.pre?.windowKind)
        assertTrue(nav.labels.contains("सेटिंग्स"))
        assertEquals("Tap Settings", nav.speechText) // no hi instruction: falls back to speech text
        assertEquals("First type a name.", nav.disabledHint["en"])
        assertEquals(listOf("android.widget.ProgressBar"), nav.loadingMarkers.single().classAny)
        assertNotNull(nav.expectedAfter)
    }

    @Test
    fun `optStringOrNull treats absent, json null, blank and literal null as null`() {
        val obj = JSONObject().put("a", JSONObject.NULL).put("b", "").put("c", "null").put("d", "x")
        assertNull(obj.optStringOrNull("a"))
        assertNull(obj.optStringOrNull("b"))
        assertNull(obj.optStringOrNull("c"))
        assertNull(obj.optStringOrNull("missing"))
        assertEquals("x", obj.optStringOrNull("d"))
    }

    @Test
    fun `malformed step is skipped instead of dropping the whole plan`() {
        val parsed = RecipeAdapter.parseStepsJson("""[{"stepId":"ok","labels":["A"]}, 7, {"stepId":"ok2"}]""")
        assertEquals(listOf("ok", "ok2"), parsed.map { it.stepId })
    }
}
