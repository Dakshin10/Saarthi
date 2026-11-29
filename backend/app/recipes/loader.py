"""Recipe loader — loads and indexes JSON recipe files."""
from __future__ import annotations

import json
from pathlib import Path
from typing import Any

RECIPES_DIR = Path(__file__).parent


def load_all_recipes() -> dict[str, dict[str, Any]]:
    """Return all recipes keyed by recipe_id."""
    recipes: dict[str, dict[str, Any]] = {}
    for f in RECIPES_DIR.rglob("*.json"):
        try:
            data = json.loads(f.read_text(encoding="utf-8"))
            recipe_id = data.get("recipe_id")
            if recipe_id:
                recipes[recipe_id] = data
        except Exception:
            pass
    return recipes


def find_recipe(
    intent_keywords: list[str], app_package: str | None = None
) -> dict[str, Any] | None:
    """Keyword and multi-word phrase lookup across JSON recipes."""
    recipes = load_all_recipes()
    cleaned_inputs = [kw.strip().lower() for kw in intent_keywords if kw and kw.strip()]
    joined_input = " ".join(cleaned_inputs)
    best_recipe: dict[str, Any] | None = None
    best_score = 0

    for recipe in recipes.values():
        if app_package and recipe.get("app_package") != app_package:
            continue
        recipe_kws = [
            str(k).strip().lower()
            for k in recipe.get("intent_keywords", [])
            if str(k).strip()
        ]
        score = 0
        for rk in recipe_kws:
            if rk in cleaned_inputs:
                score = max(score, 200 + len(rk))
            elif rk in joined_input:
                score = max(score, 100 + len(rk))
        if score > best_score:
            best_score = score
            best_recipe = recipe
    return best_recipe
