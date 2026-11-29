"""Phase 1 tests: migration, idempotent recipe import, Dijkstra path-finding, and search."""
from __future__ import annotations

import json
from pathlib import Path
from unittest.mock import AsyncMock, patch

import pytest
from sqlalchemy import func, select

from app.agent.schemas import (
    LocalizedText,
    NavAction,
    NavApp,
    NavDescriptions,
    NavDestination,
    NavEdge,
    NavEdgeStatus,
    NavElement,
    NavSource,
    SelectorKind,
)
from app.core.config import get_settings
from app.db.database import get_session_factory, init_db
from app.db.models import (
    NavAppRow,
    NavDestinationRow,
    NavEdgeRow,
    NavElementRow,
    NavScreenRow,
)
from app.integrations.gemini import GeminiRateLimitedError
from app.nav.graph import AppNavGraph, dijkstra_path, edge_cost, find_path
from app.nav.importer import import_all_recipes
from app.nav.search import search_destinations

ROOT = Path(__file__).resolve().parents[3]


async def _table_counts() -> dict[str, int]:
    async with get_session_factory()() as db:
        return {
            "apps": int(await db.scalar(select(func.count()).select_from(NavAppRow)) or 0),
            "screens": int(await db.scalar(select(func.count()).select_from(NavScreenRow)) or 0),
            "elements": int(await db.scalar(select(func.count()).select_from(NavElementRow)) or 0),
            "edges": int(await db.scalar(select(func.count()).select_from(NavEdgeRow)) or 0),
            "destinations": int(
                await db.scalar(select(func.count()).select_from(NavDestinationRow)) or 0
            ),
        }


def test_migration_0002_nav_kb_has_pgvector_tables_keys_and_indexes() -> None:
    sql = (ROOT / "backend" / "app" / "db" / "migrations" / "0002_nav_kb.sql").read_text(
        encoding="utf-8"
    )
    assert "CREATE EXTENSION IF NOT EXISTS vector;" in sql
    for table in ["nav_apps", "nav_screens", "nav_elements", "nav_edges", "nav_destinations"]:
        assert table in sql
    assert "embedding" in sql and "VECTOR(768)" in sql
    assert "idx_nav_screens_app_signature" in sql
    assert "idx_nav_edges_from_signature" in sql
    assert "UNIQUE (package, version_range, oem, system_lang)" in sql


@pytest.mark.asyncio
async def test_import_recipes_is_idempotent_and_reproduces_whatsapp_font_size_v2() -> None:
    await init_db()
    async with get_session_factory()() as db:
        first = await import_all_recipes(db, compute_embeddings=False)
    assert first.destinations >= 2

    counts_after_first = await _table_counts()

    # Running import a second time creates zero duplicates
    async with get_session_factory()() as db:
        await import_all_recipes(db, compute_embeddings=False)
    counts_after_second = await _table_counts()
    assert counts_after_second == counts_after_first

    # Reproducing font_size_v2.json exact step sequence
    recipe = json.loads(
        (ROOT / "backend" / "app" / "recipes" / "whatsapp" / "font_size_v2.json").read_text(
            encoding="utf-8"
        )
    )
    async with get_session_factory()() as db:
        path = await find_path(
            db,
            package="com.whatsapp",
            destination_id="wa.settings.chats.font_size",
        )
    assert path is not None
    expected_steps = recipe["steps"]
    assert len(path.steps) == len(expected_steps) == 6

    for got, exp in zip(path.steps, expected_steps, strict=True):
        assert got.caption == exp["caption_text"]
        assert exp["speech_text"] in (got.speech_text or "", exp["speech_text"])
        got_text_labels = [
            s.value for s in got.target.selectors if s.kind == SelectorKind.text and s.value
        ]
        for label in exp["target_spec"]["labels"]:
            assert label in got_text_labels
        got_hints = [
            s.value for s in got.target.selectors if s.kind == SelectorKind.resource_id and s.value
        ]
        for hint in exp["target_spec"]["view_id_hints"]:
            assert hint in got_hints


def test_dijkstra_penalizes_unverified_or_failing_edges_and_skips_stale() -> None:
    app = NavApp(
        package="com.example.app",
        display_name="Example",
        version_range="1.0",
        oem="aosp",
        system_lang="en",
    )
    el_fast_stale = NavElement(text=LocalizedText(en="Old shortcut"))
    el_failing = NavElement(text=LocalizedText(en="Flaky button"))
    el_a = NavElement(text=LocalizedText(en="Menu"))
    el_b = NavElement(text=LocalizedText(en="Display"))

    edges = [
        # Direct edge marked stale -> must be skipped
        NavEdge(
            app=app,
            from_signature="root",
            to_signature="dest",
            target=el_fast_stale,
            action=NavAction.click,
            source=NavSource.crawl,
            verified_count=5,
            fail_count=0,
            status=NavEdgeStatus.stale,
            step_caption="Old shortcut",
        ),
        # 1-hop active edge with fail_count=3 -> high cost (1 + 1 + 6 = 8.0)
        NavEdge(
            app=app,
            from_signature="root",
            to_signature="dest",
            target=el_failing,
            action=NavAction.click,
            source=NavSource.crawl,
            verified_count=1,
            fail_count=3,
            status=NavEdgeStatus.active,
            step_caption="Flaky button",
        ),
        # 2-hop clean verified path -> total cost (1 + 0.1) * 2 = 2.2 < 8.0
        NavEdge(
            app=app,
            from_signature="root",
            to_signature="mid",
            target=el_a,
            action=NavAction.click,
            source=NavSource.crawl,
            verified_count=10,
            fail_count=0,
            status=NavEdgeStatus.active,
            step_caption="Menu",
        ),
        NavEdge(
            app=app,
            from_signature="mid",
            to_signature="dest",
            target=el_b,
            action=NavAction.click,
            source=NavSource.crawl,
            verified_count=10,
            fail_count=0,
            status=NavEdgeStatus.active,
            step_caption="Display",
        ),
    ]
    dest = NavDestination(
        id="example.display",
        app=app,
        screen_signature="dest",
        breadcrumb="Example > Menu > Display",
        descriptions=NavDescriptions(en=["open display"], ta=[], hi=[]),
    )
    graph = AppNavGraph(
        app=app,
        app_id=1,
        screens={},
        edges_by_from={"root": [edges[0], edges[1], edges[2]], "mid": [edges[3]]},
        destinations={dest.id: dest},
    )

    path = dijkstra_path(graph, "root", "example.display")
    assert path is not None
    assert [s.caption for s in path.steps] == ["Menu", "Display"]
    assert edge_cost(edges[2]) < edge_cost(edges[1])


@pytest.mark.asyncio
async def test_semantic_search_uses_embeddings_filters_language_and_handles_429() -> None:
    # clean_db autouse fixture (conftest.py) already wiped the DB for this test
    async with get_session_factory()() as db:
        await import_all_recipes(db, compute_embeddings=False)
        # Attach distinct synthetic embeddings with current model metadata to test vector ranking
        settings = get_settings()
        rows = list((await db.execute(select(NavDestinationRow))).scalars().all())
        for r in rows:
            if r.id == "wa.settings.chats.font_size":
                r.embedding = [1.0, 0.0, 0.0, 0.0]
            else:
                r.embedding = [0.0, 1.0, 0.0, 0.0]
            r.embedding_model = settings.embedding_model
            r.embedding_version = settings.embedding_version
        await db.commit()

        with patch(
            "app.nav.search.embed_text",
            new=AsyncMock(return_value=[0.98, 0.02, 0.0, 0.0]),
        ):
            ta_hits = await search_destinations(
                db,
                "எழுத்து பெரிதாக்கு",
                app_package="com.whatsapp",
                language="ta",
                top_k=3,
            )
            assert len(ta_hits) >= 1
            assert ta_hits[0].destination.id == "wa.settings.chats.font_size"
            # font_size must score substantially higher than the others (cosine ≈ 0.98 vs ≈ 0.02)
            if len(ta_hits) > 1:
                assert ta_hits[0].score > ta_hits[1].score * 5
            assert ta_hits[0].used_embedding is True

        # 429 behavior: raise when fallback disabled, lexical fallback when enabled
        with patch(
            "app.nav.search.embed_text",
            new=AsyncMock(side_effect=GeminiRateLimitedError("Gemini 429")),
        ):
            with pytest.raises(GeminiRateLimitedError):
                await search_destinations(
                    db,
                    "எழுத்து பெரிதாக்கு",
                    app_package="com.whatsapp",
                    fallback_on_rate_limit=False,
                )

            fallback_hits = await search_destinations(
                db,
                "எழுத்து பெரிதாக்கு",
                app_package="com.whatsapp",
                language="ta",
                fallback_on_rate_limit=True,
            )
            assert len(fallback_hits) >= 1
            assert fallback_hits[0].destination.id == "wa.settings.chats.font_size"
            assert fallback_hits[0].rate_limited is True
