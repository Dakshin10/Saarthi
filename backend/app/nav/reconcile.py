"""Reconcile legacy verified recipe JSON files with saarthi_kb_seed_v1.json and DB."""
from __future__ import annotations

import json
from dataclasses import dataclass, field
from pathlib import Path

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.db.models import NavDestinationRow
from app.nav.seed_importer import DEFAULT_SEED_PATH, load_kb_seed

DEFAULT_RECIPES_DIR = Path(__file__).resolve().parents[1] / "recipes"


@dataclass
class LegacyRecipeSummary:
    recipe_id: str
    app_package: str
    file_path: str
    matched_seed_task_id: str | None = None


@dataclass
class ReconcileReport:
    legacy_recipes: list[LegacyRecipeSummary] = field(default_factory=list)
    seed_tasks_count: int = 0
    matched_count: int = 0
    unmatched_legacy_ids: list[str] = field(default_factory=list)
    active_recipe_rows_in_db: int = 0


def _match_recipe_to_seed(
    recipe_id: str,
    app_package: str,
    goal: str,
    seed_tasks: list[tuple[str, str, str]],
) -> str | None:
    low_id = recipe_id.lower()
    low_goal = goal.lower()
    for task_id, task_pkg, task_goal in seed_tasks:
        if task_pkg != app_package and task_pkg not in app_package:
            continue
        if "font" in low_id and "font" in task_id:
            return task_id
        if "notification" in low_id and "notification" in task_id:
            return task_id
        if "wallpaper" in low_id and "wallpaper" in task_id:
            return task_id
        if low_goal and any(w in task_goal.lower() for w in low_goal.split() if len(w) > 4):
            return task_id
    return None


async def reconcile_recipes_with_kb(
    db: AsyncSession,
    *,
    recipes_dir: Path = DEFAULT_RECIPES_DIR,
    seed_path: Path = DEFAULT_SEED_PATH,
) -> ReconcileReport:
    seed = load_kb_seed(seed_path)
    seed_tuples: list[tuple[str, str, str]] = []
    for t in seed.tasks:
        pkg = t.packages[0] if t.packages else (
            "com.android.settings" if t.app == "settings" else t.app
        )
        seed_tuples.append((t.id, pkg, t.goal_en))

    report = ReconcileReport(seed_tasks_count=len(seed.tasks))
    for path in sorted(recipes_dir.rglob("*.json")):
        if "seed" in path.parts:
            continue
        raw = json.loads(path.read_text(encoding="utf-8"))
        rec_id = str(raw.get("recipe_id", path.stem))
        pkg = str(raw.get("app_package", ""))
        goal = " ".join(str(x) for x in (raw.get("intent_keywords") or []))
        matched_task = _match_recipe_to_seed(rec_id, pkg, goal, seed_tuples)
        summary = LegacyRecipeSummary(
            recipe_id=rec_id,
            app_package=pkg,
            file_path=str(path),
            matched_seed_task_id=matched_task,
        )
        report.legacy_recipes.append(summary)
        if matched_task is not None:
            report.matched_count += 1
        else:
            report.unmatched_legacy_ids.append(rec_id)

    active_recipes = (
        await db.execute(
            select(NavDestinationRow).where(
                NavDestinationRow.source == "recipe",
                NavDestinationRow.status == "active",
            )
        )
    ).scalars().all()
    report.active_recipe_rows_in_db = len(active_recipes)
    return report
