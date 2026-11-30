"""Recipe loader — loads, upgrades legacy v1 recipes to v2, and indexes JSON recipe files."""
from __future__ import annotations

import json
from copy import deepcopy
from pathlib import Path
from typing import Any

RECIPES_DIR = Path(__file__).parent


def _derive_pre_from_target(
    target_spec: dict[str, Any], default_package: str
) -> dict[str, Any]:
    pkg = target_spec.get("package") or default_package
    labels = list(target_spec.get("labels") or target_spec.get("text_any") or [])
    must_have: list[dict[str, Any]] = []
    if labels:
        must_have.append({"text_any": labels[:4]})
    elif target_spec.get("view_id_hints"):
        must_have.append({"resource_id": str(target_spec["view_id_hints"][0])})
    return {
        "package": pkg,
        "window_kind": "ANY",
        "title_any": [],
        "must_have": must_have,
        "must_not_have": [],
        "fingerprint": [],
    }


def _derive_instructions(step: dict[str, Any]) -> dict[str, str]:
    existing = dict(step.get("instructions") or step.get("instructions_by_lang") or {})
    caption = str(step.get("caption_text") or "").strip()
    speech = str(step.get("speech_text") or caption).strip()
    if "en" not in existing and (caption or speech):
        existing["en"] = caption or speech
    if "ta" not in existing and speech:
        existing["ta"] = speech
    if "hi" not in existing and speech:
        existing["hi"] = speech
    return existing


def _infer_action(step: dict[str, Any]) -> str:
    if step.get("action"):
        return str(step["action"]).upper()
    roles = [str(r).lower() for r in (step.get("target_spec", {}).get("roles") or [])]
    if any(r in ("switch", "checkbox") for r in roles):
        return "TOGGLE"
    return "TAP"


def upgrade_legacy_recipe(recipe: dict[str, Any]) -> dict[str, Any]:
    """
    Backward-compatibility adapter: converts any v1 recipe into a v2-enriched recipe dict
    with derived `pre`, `action`, `instructions`, `expected_dialogs`, `optional`, and `goal_post`
    while preserving all v1 fields intact.
    """
    upgraded = deepcopy(recipe)
    app_pkg = str(upgraded.get("app_package") or "")
    upgraded.setdefault("nav_graph_ref", app_pkg or None)

    if upgraded.get("goal_post") is None and upgraded.get("completion_check") is not None:
        upgraded["goal_post"] = deepcopy(upgraded["completion_check"])

    new_steps: list[dict[str, Any]] = []
    for step in upgraded.get("steps") or []:
        st = deepcopy(step)
        target_spec = dict(st.get("target_spec") or {})
        if not target_spec.get("text_any") and target_spec.get("labels"):
            target_spec["text_any"] = list(target_spec["labels"])
        if not target_spec.get("resource_id") and target_spec.get("view_id_hints"):
            target_spec["resource_id"] = str(target_spec["view_id_hints"][0])
        if not target_spec.get("position_prior") and target_spec.get("region_hint"):
            target_spec["position_prior"] = target_spec["region_hint"]
        st["target_spec"] = target_spec

        if st.get("pre") is None:
            st["pre"] = _derive_pre_from_target(target_spec, app_pkg)
        st["action"] = _infer_action(st)
        instr = _derive_instructions(st)
        st["instructions"] = instr
        if not st.get("instructions_by_lang"):
            st["instructions_by_lang"] = dict(instr)
        st.setdefault("expected_dialogs", [])
        st.setdefault("optional", False)
        new_steps.append(st)

    upgraded["steps"] = new_steps
    return upgraded


def load_all_recipes() -> dict[str, dict[str, Any]]:
    """Return all recipes keyed by recipe_id (upgraded via legacy adapter)."""
    recipes: dict[str, dict[str, Any]] = {}
    for f in RECIPES_DIR.rglob("*.json"):
        if f.parent.name == "seed":
            continue
        try:
            data = json.loads(f.read_text(encoding="utf-8"))
            recipe_id = data.get("recipe_id")
            if recipe_id:
                recipes[recipe_id] = upgrade_legacy_recipe(data)
        except Exception:
            pass
    return recipes


def find_recipe(
    intent_keywords: list[str], app_package: str | None = None
) -> dict[str, Any] | None:
    """Simple keyword-based recipe lookup (embedding similarity in backlog)."""
    recipes = load_all_recipes()
    joined = " ".join(k.lower() for k in intent_keywords if k).strip()
    for recipe in recipes.values():
        if app_package and recipe.get("app_package") != app_package:
            continue
        recipe_kws = [k.lower() for k in recipe.get("intent_keywords", [])]
        if any(rk in joined for rk in recipe_kws):
            return recipe
        for kw in intent_keywords:
            if kw.lower() in recipe_kws:
                return recipe
    return None
