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
    """Simple keyword-based recipe lookup (embedding similarity in backlog)."""
    recipes = load_all_recipes()
    for recipe in recipes.values():
        if app_package and recipe.get("app_package") != app_package:
            continue
        for kw in intent_keywords:
            if kw.lower() in [k.lower() for k in recipe.get("intent_keywords", [])]:
                return recipe
    return None
