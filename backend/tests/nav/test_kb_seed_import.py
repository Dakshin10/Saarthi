"""KB Fill Phase 1 tests: seed validation, idempotency, placeholder hygiene, seed isolation."""
from __future__ import annotations

import json

import pytest
from sqlalchemy import select

from app.agent.nodes.plan import plan_node
from app.agent.schemas import Preferences
from app.agent.state import SessionState
from app.db.database import get_session_factory
from app.db.models import NavDestinationRow, NavEdgeRow
from app.nav.fallbacks import (
    get_quick_settings_tile_hints,
    get_seed_hints_for_live_agent,
    get_settings_search_fallback_hints,
)
from app.nav.planner import plan_from_nav_kb
from app.nav.search import search_destinations
from app.nav.seed_importer import import_kb_seed, load_kb_seed


@pytest.mark.asyncio
async def test_seed_import_idempotent_and_no_placeholders_persisted() -> None:
    seed = load_kb_seed()
    assert len(seed.tasks) == 35
    total_variants = sum(len(t.variants) for t in seed.tasks)
    assert total_variants == 82

    async with get_session_factory()() as db:
        s1 = await import_kb_seed(db, compute_embeddings=True)
        assert s1.tasks_seen == 35
        assert s1.variants_imported == 82
        assert s1.edges_created > 0
        await db.commit()

        # Idempotent re-import must not fail or duplicate rows
        s2 = await import_kb_seed(db, compute_embeddings=False)
        assert s2.variants_imported == 82
        assert s2.edges_created == 0
        await db.commit()

        dests = list((await db.execute(select(NavDestinationRow))).scalars().all())
        assert len(dests) == 82
        assert all(d.status == "seed" and d.source == "web_seed" and d.needs_review for d in dests)

        # Ensure zero <placeholder> strings leaked into descriptions, done_when, or labels
        for d in dests:
            assert "<" not in (d.done_when_json or "")
            assert "<" not in (d.descriptions_json or "")

        edges = list((await db.execute(select(NavEdgeRow))).scalars().all())
        assert edges
        for e in edges:
            assert e.status == "seed"
            assert "<" not in (e.label_variants_json or "")
            assert "<" not in (e.expected_after_json or "")
            target = json.loads(e.target_json)
            for lbl in target.get("labels", []):
                assert "<" not in lbl


@pytest.mark.asyncio
async def test_seed_never_returned_as_plan_ahead_only_live_hints() -> None:
    async with get_session_factory()() as db:
        await import_kb_seed(db, compute_embeddings=True)
        await db.commit()

        # Default search excludes seed
        default_hits = await search_destinations(
            db,
            "send a photo on WhatsApp",
            app_package="com.whatsapp",
            language="en",
        )
        assert default_hits == []

        # plan_from_nav_kb never returns seed-only paths
        kb_res = await plan_from_nav_kb(
            db,
            query="send a photo on WhatsApp",
            app_package="com.whatsapp",
            language="en",
        )
        assert kb_res is None

        # include_seed=True returns seed route hints only
        hints = await get_seed_hints_for_live_agent(
            db,
            query="send a photo on WhatsApp",
            app_package="com.whatsapp",
            language="en",
        )
        assert hints

    # plan_node keeps seed routes out of plan-ahead
    # (enters live_agent with seed hint when screen is sent)
    out = await plan_node(
        SessionState(
            session_id="s_seed_iso",
            prefs=Preferences(language="en"),
            transcript="send a photo on WhatsApp",
            app="WhatsApp",
            goal="send a photo on WhatsApp",
            snapshot={"snapshot_id": "snap1", "package": "com.whatsapp", "elements": []},
        )
    )
    assert out["plan"] is None
    assert out["live_agent_active"] is True
    assert out["high_level_plan"]


def test_universal_fallbacks_settings_search_and_quick_tiles() -> None:
    search_hints = get_settings_search_fallback_hints("screen timeout")
    assert any("Search" in h for h in search_hints)

    xiaomi_tile = get_quick_settings_tile_hints("turn on torch", oem="xiaomi")
    assert xiaomi_tile is not None
    assert "HyperOS" in xiaomi_tile[0]
    assert "Torch" in xiaomi_tile[1]
