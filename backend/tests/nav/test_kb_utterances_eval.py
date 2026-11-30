"""KB Phase 6 tests: utterance expansion, zero UI-label mutation, 5-bucket retrieval eval."""

from __future__ import annotations

import asyncio
import re
import sys
from pathlib import Path

from sqlalchemy import select

import app.db.database as db_mod
from app.core.config import get_settings
from app.db.database import init_db
from app.db.models import NavDestinationRow, NavEdgeRow
from app.nav.seed_importer import import_kb_seed, load_kb_seed
from app.nav.utterance_expand import (
    BUCKETS,
    expand_task_utterances,
    populate_synthetic_utterances,
)

_REPO_ROOT = Path(__file__).resolve().parents[3]
if str(_REPO_ROOT) not in sys.path:
    sys.path.insert(0, str(_REPO_ROOT))

from eval.kb_retrieval_eval import run_kb_retrieval_eval  # noqa: E402


def _norm(s: str) -> str:
    return re.sub(r"\s+", " ", s.strip().lower())


def test_utterance_expansion_count_and_zero_eval_leakage() -> None:
    seed = load_kb_seed()
    assert len(seed.tasks) == 35
    for task in seed.tasks:
        expanded = expand_task_utterances(task, per_bucket=10)
        held_out = {
            _norm(u)
            for u in (
                *task.utterances.en,
                *task.utterances.ta,
                *task.utterances.hi,
                *task.utterances.tanglish,
                *task.utterances.hinglish,
            )
            if u.strip()
        }
        for bucket in BUCKETS:
            variants = expanded[bucket]
            assert len(variants) >= 10, f"{task.id}.{bucket} produced {len(variants)} < 10"
            assert len({_norm(v) for v in variants}) == len(variants)
            for v in variants:
                assert _norm(v) not in held_out, f"Eval leakage in {task.id}.{bucket}: {v!r}"


def test_populate_preserves_ui_labels_and_eval_runs_all_five_buckets(tmp_path) -> None:
    old_url = get_settings().database_url
    get_settings().database_url = f"sqlite+aiosqlite:///{tmp_path / 'kb_p6.db'}"
    db_mod._engine = None
    db_mod._session_factory = None
    try:
        asyncio.run(init_db(drop_first=True))
        factory = db_mod.get_session_factory()

        async def _check() -> None:
            async with factory() as db:
                await import_kb_seed(db, compute_embeddings=False)
                before_edges = {
                    e.id: (e.target_json, e.label_variants_json)
                    for e in (await db.execute(select(NavEdgeRow))).scalars().all()
                }
                count = await populate_synthetic_utterances(db, per_bucket=10)
                assert count == 82
                await db.commit()

                # UI menu labels on NavEdgeRow must remain 100% untouched
                after_edges = {
                    e.id: (e.target_json, e.label_variants_json)
                    for e in (await db.execute(select(NavEdgeRow))).scalars().all()
                }
                assert before_edges == after_edges

                dest = (await db.execute(select(NavDestinationRow).limit(1))).scalar_one()
                assert dest.synthetic_utterances_json is not None

        asyncio.run(_check())
    finally:
        if db_mod._engine is not None:
            asyncio.run(db_mod._engine.dispose())
        db_mod._engine = None
        db_mod._session_factory = None
        get_settings().database_url = old_url

    report = asyncio.run(run_kb_retrieval_eval())
    assert report["zero_leakage_held_out"] is True
    assert set(report["buckets"].keys()) == set(BUCKETS)
    assert report["overall"]["queries"] > 0
    assert report["overall"]["top3_accuracy"] >= 0.50
