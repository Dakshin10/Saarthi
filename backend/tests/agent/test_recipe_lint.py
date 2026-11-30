"""Recipe & JSON Schema CI lint checks (IMPLEMENTATION_PLAN section 5 #2)."""
from __future__ import annotations

import json
from pathlib import Path
from typing import Any

from app.agent.schemas import Plan
from app.nav.ingest import detect_pii_reason
from app.recipes.loader import load_all_recipes

REPO_ROOT = Path(__file__).resolve().parents[3]
SCHEMAS_DIR = REPO_ROOT / "docs" / "schemas"
FORBIDDEN_COORDINATE_KEYS = {"x", "y", "bounds", "bounds_px", "bounds_norm", "rect", "coords"}


def _walk_keys(obj: Any, path: str = "") -> list[str]:
    bad: list[str] = []
    if isinstance(obj, dict):
        for k, v in obj.items():
            full = f"{path}.{k}" if path else str(k)
            if str(k).lower() in FORBIDDEN_COORDINATE_KEYS:
                bad.append(full)
            bad.extend(_walk_keys(v, full))
    elif isinstance(obj, list):
        for idx, item in enumerate(obj):
            bad.extend(_walk_keys(item, f"{path}[{idx}]"))
    return bad


def test_all_recipes_validate_and_have_required_languages_and_goal_post() -> None:
    recipes = load_all_recipes()
    assert len(recipes) >= 5
    for recipe_id, raw in recipes.items():
        plan_payload = {
            "plan_id": recipe_id,
            "recipe_id": recipe_id,
            "plan_version": raw.get("plan_version", 1),
            "goal": recipe_id,
            "app_package": raw["app_package"],
            "app_version_range": raw.get("app_version_range"),
            "steps": raw["steps"],
            "completion_check": raw["completion_check"],
            "goal_post": raw.get("goal_post"),
            "nav_graph_ref": raw.get("nav_graph_ref"),
            "interstitials": raw.get("interstitials", []),
        }
        plan = Plan.model_validate(plan_payload)
        assert plan.goal_post is not None, f"{recipe_id} missing goal_post"
        assert len(plan.steps) >= 1, f"{recipe_id} has no steps"
        bad_keys = _walk_keys(raw)
        assert bad_keys == [], f"{recipe_id} contains forbidden coordinate keys: {bad_keys}"

        for step in plan.steps:
            for lang in ("en", "ta", "hi"):
                assert step.instructions.get(lang, "").strip(), (
                    f"{recipe_id}:{step.step_id} missing {lang} instruction"
                )
            assert detect_pii_reason(step.speech_text) is None
            assert detect_pii_reason(step.caption_text) is None


def test_docs_json_schemas_load_and_include_v2_extensions() -> None:
    schema_files = sorted(SCHEMAS_DIR.glob("*.json"))
    assert len(schema_files) >= 6
    parsed: dict[str, dict[str, Any]] = {}
    for f in schema_files:
        data = json.loads(f.read_text(encoding="utf-8"))
        assert isinstance(data, dict)
        assert data.get("title")
        parsed[f.name] = data

    target_props = parsed["TargetSpec.json"]["properties"]
    assert "oem_labels" in target_props
    assert "text_any" in target_props
    assert "position_prior" in target_props

    plan_props = parsed["Plan.json"]["properties"]
    assert "app_version_range" in plan_props
    assert "goal_post" in plan_props
    assert "interstitials" in plan_props

    step_props = parsed["StepSpec.json"]["properties"]
    assert "pre" in step_props
    assert "disabled_hint" in step_props
    assert "loading_markers" in step_props
