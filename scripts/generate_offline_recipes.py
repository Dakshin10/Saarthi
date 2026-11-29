"""Generate Android asset recipes and Dart offline recipes from backend/app/recipes/.

Backend recipes are the single source of truth. Run this script whenever a
recipe in backend/app/recipes/ changes; backend/tests/test_recipe_drift.py
verifies that the generated outputs are in sync.
"""
from __future__ import annotations

import json
from pathlib import Path
from typing import Any

REPO_ROOT = Path(__file__).resolve().parent.parent
BACKEND_RECIPES_DIR = REPO_ROOT / "backend" / "app" / "recipes"
ANDROID_ASSETS_DIR = REPO_ROOT / "mobile" / "android" / "app" / "src" / "main" / "assets" / "recipes"
DART_GENERATED_FILE = REPO_ROOT / "mobile" / "lib" / "core" / "offline_recipes.g.dart"


def _normalize_recipe(raw: dict[str, Any]) -> dict[str, Any]:
    steps_out: list[dict[str, Any]] = []
    for step in raw.get("steps", []):
        spec = step.get("target_spec") or {}
        expected_after = step.get("expected_after") or {}
        assist = step.get("assist") or {}
        expected_pkg = None
        if assist.get("type") == "OPEN_APP":
            expected_pkg = assist.get("package") or expected_after.get("package")
        elif step.get("instruction_key") in {"open_app", "ensure_whatsapp_open", "open_settings"}:
            expected_pkg = expected_after.get("package")

        steps_out.append(
            {
                "stepId": step["step_id"],
                "caption": step.get("caption_text") or "Tap here",
                "speechText": step.get("speech_text") or step.get("caption_text") or "Tap here",
                "labels": list(spec.get("labels") or []),
                "viewIdHints": list(spec.get("view_id_hints") or []),
                "roles": list(spec.get("roles") or []),
                "regionHint": spec.get("region_hint"),
                "expectedPackage": expected_pkg,
            }
        )

    return {
        "recipeId": raw["recipe_id"],
        "version": raw.get("version", "1.0"),
        "appPackage": raw["app_package"],
        "intentKeywords": list(raw.get("intent_keywords") or []),
        "steps": steps_out,
    }


def _render_dart(recipes: list[dict[str, Any]]) -> str:
    payload_json = json.dumps(recipes, ensure_ascii=False, indent=2)
    # Escape $ for Dart raw/normal string; use raw triple-quoted string r'''...'''
    if "'''" in payload_json:
        raise ValueError("Recipe JSON cannot contain triple single quotes")
    return (
        "// GENERATED FILE — DO NOT EDIT BY HAND.\n"
        "// Source of truth: backend/app/recipes/**/*.json\n"
        "// Regenerate with: python scripts/generate_offline_recipes.py\n\n"
        "import 'dart:convert';\n\n"
        "import 'app_language.dart';\n"
        "import 'backend_api.dart';\n\n"
        "class OfflineRecipes {\n"
        "  static const String _rawJson = r'''\n"
        f"{payload_json}\n"
        "''';\n\n"
        "  static List<Map<String, dynamic>>? _cached;\n\n"
        "  static List<Map<String, dynamic>> get all {\n"
        "    return _cached ??= (jsonDecode(_rawJson) as List<dynamic>)\n"
        "        .cast<Map<String, dynamic>>();\n"
        "  }\n\n"
        "  static GuidancePlan match(String message, AppLanguage lang) {\n"
        "    final lower = message.trim().toLowerCase();\n"
        "    Map<String, dynamic>? best;\n"
        "    var bestScore = 0;\n"
        "    for (final recipe in all) {\n"
        "      final keywords = (recipe['intentKeywords'] as List<dynamic>)\n"
        "          .map((e) => e.toString().toLowerCase());\n"
        "      var score = 0;\n"
        "      for (final kw in keywords) {\n"
        "        if (kw.isNotEmpty && lower.contains(kw)) {\n"
        "          score += kw.length;\n"
        "        }\n"
        "      }\n"
        "      if (score > bestScore) {\n"
        "        bestScore = score;\n"
        "        best = recipe;\n"
        "      }\n"
        "    }\n"
        "    if (best == null) {\n"
        "      return GuidancePlan(\n"
        "        replyText: pickLang(\n"
        "          lang,\n"
        "          en: \"I'm offline and don't have a saved guide for that yet. Try WhatsApp font size or Phone text size, or connect to the server.\",\n"
        "          ta: 'இணையம் இல்லாததால் இதற்கான வழிகாட்டி இல்லை. WhatsApp அல்லது போன் எழுத்து அளவை முயற்சிக்கவும்.',\n"
        "          hi: 'ऑफ़लाइन होने के कारण इसका गाइड उपलब्ध नहीं है। WhatsApp या फ़ोन टेक्स्ट साइज़ आज़माएँ, या सर्वर से जुड़ें।',\n"
        "        ),\n"
        "        appPackage: null,\n"
        "        steps: const [],\n"
        "        completionText: '',\n"
        "        launchTargetOnStart: false,\n"
        "      );\n"
        "    }\n"
        "    final chosen = best;\n"
        "    final rawSteps = (chosen['steps'] as List<dynamic>).cast<Map<String, dynamic>>();\n"
        "    final steps = rawSteps\n"
        "        .map(\n"
        "          (s) => GuidanceStepItem(\n"
        "            stepId: s['stepId'] as String?,\n"
        "            caption: s['caption'] as String,\n"
        "            speechText: s['speechText'] as String,\n"
        "            labels: (s['labels'] as List<dynamic>).map((e) => e.toString()).toList(),\n"
        "            viewIdHints:\n"
        "                (s['viewIdHints'] as List<dynamic>).map((e) => e.toString()).toList(),\n"
        "            roles: (s['roles'] as List<dynamic>).map((e) => e.toString()).toList(),\n"
        "            regionHint: s['regionHint'] as String?,\n"
        "            expectedPackage: s['expectedPackage'] as String?,\n"
        "          ),\n"
        "        )\n"
        "        .toList();\n"
        "    return GuidancePlan(\n"
        "      replyText: pickLang(\n"
        "        lang,\n"
        "        en: \"Sure! I'll guide you step by step.\",\n"
        "        ta: 'சரி! படிப்படியாக வழிகாட்டுகிறேன்.',\n"
        "        hi: 'ज़रूर! मैं आपको कदम दर कदम बताऊँगा।',\n"
        "      ),\n"
        "      appPackage: chosen['appPackage'] as String?,\n"
        "      steps: steps,\n"
        "      completionText: pickLang(\n"
        "        lang,\n"
        "        en: 'Done! Task completed.',\n"
        "        ta: 'முடிந்தது! பணி நிறைவடைந்தது.',\n"
        "        hi: 'हो गया! कार्य पूरा हुआ।',\n"
        "      ),\n"
        "      launchTargetOnStart: false,\n"
        "    );\n"
        "  }\n"
        "}\n"
    )


def build_outputs() -> dict[Path, str]:
    recipe_files = sorted(BACKEND_RECIPES_DIR.rglob("*.json"))
    if not recipe_files:
        raise RuntimeError(f"No recipes found under {BACKEND_RECIPES_DIR}")

    normalized: list[dict[str, Any]] = []
    outputs: dict[Path, str] = {}
    for path in recipe_files:
        raw = json.loads(path.read_text(encoding="utf-8"))
        item = _normalize_recipe(raw)
        normalized.append(item)
        out_name = f"{item['recipeId']}.json"
        outputs[ANDROID_ASSETS_DIR / out_name] = json.dumps(item, ensure_ascii=False, indent=2) + "\n"

    outputs[DART_GENERATED_FILE] = _render_dart(normalized)
    return outputs


def main() -> None:
    outputs = build_outputs()
    for path, content in outputs.items():
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")
        print(f"wrote {path.relative_to(REPO_ROOT)}")


if __name__ == "__main__":
    main()
