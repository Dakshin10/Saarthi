"""Phase 3 tests: Dynamic App Memory, 5-layer cascade, PII/consent gates, coverage farm."""
from __future__ import annotations

import importlib.util
import sys
from pathlib import Path
from unittest.mock import AsyncMock, patch

import pytest
from sqlalchemy import select

from app.agent.nodes.plan import plan_node
from app.agent.schemas import Preferences
from app.agent.state import SessionState
from app.db.database import get_session_factory
from app.db.models import (
    NavElementKnowledgeRow,
    NavScreenRow,
    NavSubtaskRow,
    NavTaskMemoryRow,
    TraceLogRow,
)
from app.nav.memory import (
    build_compact_graph_summary,
    check_version_staleness,
    cluster_page_key,
    drain_explore_tasks,
    enqueue_explore_page,
    explore_page_now,
    get_page_knowledge,
    is_package_memory_allowed,
    mine_composite_shortcuts,
    plan_from_subtask_graph,
    record_completed_task,
    record_task_outcome,
    search_task_memory,
    store_element_knowledge,
)


@pytest.mark.asyncio
async def test_page_clustering_explore_and_dedup_queue() -> None:
    elements_a = [
        {"id": "e1", "role": "button", "text": "Chats", "resource_id": "com.wa:id/tab_chats"},
        {"id": "e2", "role": "button", "text": "Status", "resource_id": "com.wa:id/tab_status"},
        {"id": "e3", "role": "button", "text": "Calls", "resource_id": "com.wa:id/tab_calls"},
        {"id": "e4", "role": "button", "text": "Settings", "resource_id": "com.wa:id/menu"},
        {"id": "e5", "role": "button", "text": "Search", "resource_id": "com.wa:id/search"},
    ]
    elements_a_variant = elements_a[:4] + [
        {"id": "e5", "role": "button", "text": "Search", "resource_id": "com.wa:id/search"},
        {"id": "e6", "role": "text", "text": "Archived", "resource_id": "com.wa:id/archived"},
    ]

    async with get_session_factory()() as db:
        pk1, _row1, _ = await cluster_page_key(
            db,
            package="com.example.chat",
            elements=elements_a,
            screen_signature="sig_home_1",
        )
        pk2, _row2, _ = await cluster_page_key(
            db,
            package="com.example.chat",
            elements=elements_a_variant,
            screen_signature="sig_home_variant",
        )
        assert pk1 == pk2

        explored_pk = await explore_page_now(
            db,
            package="com.example.chat",
            elements=elements_a,
            screen_signature="sig_home_1",
            use_llm=False,
        )
        assert explored_pk == pk1
        info = await get_page_knowledge(db, package="com.example.chat", page_key=pk1)
        assert info["page_description"]
        assert len(info["subtasks"]) >= 1
        assert len(info["elements"]) >= 1

        summary = await build_compact_graph_summary(db, package="com.example.chat")
        assert len(summary) <= 6000
        assert pk1 in summary

    # Background enqueue deduplication + safety skip on financial apps
    assert enqueue_explore_page(
        package="net.one97.paytm", elements=elements_a, screen_signature="sig_pay"
    ) is False
    scheduled = enqueue_explore_page(
        package="com.example.chat",
        elements=elements_a,
        screen_signature="sig_dedup_test",
    )
    dup = enqueue_explore_page(
        package="com.example.chat",
        elements=elements_a,
        screen_signature="sig_dedup_test",
    )
    assert scheduled is True
    assert dup is False
    await drain_explore_tasks()


@pytest.mark.asyncio
async def test_consent_pii_promotion_decay_version_and_composites() -> None:
    sample_steps = [
        {
            "from_signature": "pg_root",
            "to_signature": "pg_settings",
            "selector_key": "menu_settings",
            "target_label": "Settings",
            "action": "click",
            "caption_text": "Tap on Settings",
        },
        {
            "from_signature": "pg_settings",
            "to_signature": "pg_dark",
            "selector_key": "dark_mode",
            "target_label": "Dark mode",
            "action": "click",
            "caption_text": "Tap Dark mode",
        },
    ]

    async with get_session_factory()() as db:
        # Invariant 6: consent_trace=False writes ZERO rows
        no_consent = await record_completed_task(
            db,
            install_id="inst_1",
            consent_trace=False,
            package="com.example.reader",
            goal="Turn on dark mode",
            steps=sample_steps,
        )
        assert no_consent is None
        assert len((await db.execute(select(NavTaskMemoryRow))).scalars().all()) == 0
        assert len((await db.execute(select(TraceLogRow))).scalars().all()) == 0

        # Invariant 6: PII / user text / phone / email / person name rejected
        with pytest.raises(ValueError, match="PII"):
            await record_completed_task(
                db,
                install_id="inst_1",
                consent_trace=True,
                package="com.example.reader",
                goal="Send message to 9876543210",
                steps=sample_steps,
            )
        with pytest.raises(ValueError, match="PII"):
            await record_completed_task(
                db,
                install_id="inst_1",
                consent_trace=True,
                package="com.example.reader",
                goal="Call Mr. Sharma today",
                steps=sample_steps,
            )

        # N=1 install stays 'candidate' (not active yet)
        cand = await record_completed_task(
            db,
            install_id="inst_1",
            consent_trace=True,
            package="com.example.reader",
            goal="Turn on dark mode",
            steps=sample_steps,
            app_version="1.0.0",
        )
        assert cand is not None
        assert cand.status == "candidate"
        assert cand.distinct_installs == 1
        assert await search_task_memory(
            db, query="Turn on dark mode", app_package="com.example.reader"
        ) == []

        # N=2 distinct installs auto-promotes to 'active' and becomes searchable
        promoted = await record_completed_task(
            db,
            install_id="inst_2",
            consent_trace=True,
            package="com.example.reader",
            goal="Turn on dark mode",
            steps=sample_steps,
            app_version="1.0.0",
        )
        assert promoted is not None
        assert promoted.status == "active"
        assert promoted.distinct_installs == 2

        hits = await search_task_memory(
            db, query="dark mode", app_package="com.example.reader"
        )
        assert hits
        assert hits[0].task.task_id == promoted.task_id

        # App version mismatch flags needs_reverify and marks stale_version in hits
        flagged = await check_version_staleness(
            db, package="com.example.reader", observed_app_version="2.0.0"
        )
        assert flagged == 1
        stale_hits = await search_task_memory(
            db,
            query="dark mode",
            app_package="com.example.reader",
            app_version="2.0.0",
        )
        assert stale_hits and stale_hits[0].stale_version is True

        # Failure decay (< 0.6 success rate) transitions to 'stale'
        for _ in range(3):
            decayed = await record_task_outcome(
                db,
                package="com.example.reader",
                task_id=promoted.task_id,
                succeeded=False,
            )
        assert decayed is not None
        assert decayed.status == "stale"

        # Composite shortcut mining
        pk1, scr1, _ = await cluster_page_key(
            db,
            package="com.example.reader",
            elements=[
                {
                    "id": "a",
                    "role": "button",
                    "text": "Settings",
                    "resource_id": "com.example.reader:id/settings",
                }
            ],
            screen_signature="r_home",
        )
        pk2, _, _ = await cluster_page_key(
            db,
            package="com.example.reader",
            elements=[
                {
                    "id": "b",
                    "role": "button",
                    "text": "Text size",
                    "resource_id": "com.example.reader:id/text_size",
                }
            ],
            screen_signature="r_settings",
        )
        await store_element_knowledge(
            db,
            app_id=scr1.app_id,
            package="com.example.reader",
            page_key=pk1,
            selector_key="settings_btn",
            label="Settings",
            lead_to_page_key=pk2,
            lead_to_description="Settings screen",
        )
        db.add(
            NavSubtaskRow(
                app_id=scr1.app_id,
                package="com.example.reader",
                page_key=pk2,
                title="Increase text size",
                goal="Make reader text bigger",
                steps_json=(
                    '[{"action":"click","target_label":"Text size",'
                    '"caption_text":"Tap Text size"}]'
                ),
                status="active",
            )
        )
        await db.flush()
        mined = await mine_composite_shortcuts(db, package="com.example.reader")
        assert mined >= 1
        assert len(
            (await db.execute(select(NavElementKnowledgeRow))).scalars().all()
        ) >= 1
        assert len((await db.execute(select(NavScreenRow))).scalars().all()) >= 2


@pytest.mark.asyncio
async def test_five_layer_cascade_and_subtask_unknown_gap() -> None:
    # Layer 1: Device shortcut without LLM call
    l1 = await plan_node(
        SessionState(
            session_id="s_l1",
            install_id="i1",
            prefs=Preferences(language="en"),
            transcript="open bluetooth settings",
            app="Settings",
            goal="open bluetooth settings",
        )
    )
    assert l1["plan_layer"] == "device_shortcut"
    assert l1["plan"]["app_package"] == "com.android.settings"
    assert l1["gemini_calls"] == 0

    # Layer 3: Sub-task graph planner -> UNKNOWN gap cleanly passes hints to Layer 4
    async with get_session_factory()() as db:
        await explore_page_now(
            db,
            package="com.example.notes",
            elements=[{"id": "n1", "role": "button", "text": "Folders"}],
            screen_signature="notes_home",
            use_llm=False,
        )
        await db.commit()

        fake_client = AsyncMock()
        fake_client.structured = AsyncMock(
            return_value={
                "has_unknown_gap": True,
                "confidence": 0.4,
                "steps": [
                    {
                        "caption": "Tap Folders",
                        "speech": "Tap Folders.",
                        "target_label": "Folders",
                        "action": "click",
                        "status": "KNOWN",
                    },
                    {
                        "caption": "Find archive toggle",
                        "speech": "Look for archive.",
                        "target_label": None,
                        "action": "UNKNOWN",
                        "status": "UNKNOWN",
                    },
                ],
            }
        )
        with patch("app.nav.memory.get_llm_client", return_value=fake_client):
            outcome = await plan_from_subtask_graph(
                db,
                package="com.example.notes",
                goal="archive old notes",
            )
        assert outcome.plan is None
        assert outcome.has_unknown_gap is True
        assert "Tap Folders" in outcome.high_level_hints

        # Cascade through plan_node into live_agent with subtask hint preserved
        with (
            patch("app.nav.memory.get_llm_client", return_value=fake_client),
            patch(
                "app.agent.nodes.plan.fetch_grounded_high_level_plan",
                new=AsyncMock(return_value=([], [])),
            ),
        ):
            out = await plan_node(
                SessionState(
                    session_id="s_l3_fallthrough",
                    install_id="i1",
                    transcript="archive old notes in notes",
                    app="Notes",
                    goal="archive old notes",
                    device_apps=[{"label": "Notes", "package_name": "com.example.notes"}],
                    snapshot={"package": "com.example.notes", "elements": []},
                )
            )
        assert out["plan_layer"] == "live_agent"
        assert out["live_agent_active"] is True
        assert "Tap Folders" in out["high_level_plan"]


@pytest.mark.asyncio
async def test_coverage_farm_refuses_financial_and_remote_apps() -> None:
    repo_root = Path(__file__).resolve().parents[3]
    farm_path = repo_root / "scripts" / "coverage_farm.py"
    spec = importlib.util.spec_from_file_location("coverage_farm", farm_path)
    assert spec is not None and spec.loader is not None
    farm = importlib.util.module_from_spec(spec)
    sys.modules["coverage_farm"] = farm
    spec.loader.exec_module(farm)

    assert not is_package_memory_allowed("com.phonepe.app")
    assert not is_package_memory_allowed("com.teamviewer.teamviewer.market.mobile")
    with pytest.raises(farm.RefusedPackageError):
        await farm.run_farm(
            ["com.whatsapp", "net.one97.paytm", "com.anydesk.anydeskandroid"],
            dry_run=True,
            strict_reject=True,
        )

    res = await farm.run_farm(
        ["com.example.safeapp", "com.phonepe.app"],
        dry_run=True,
        use_llm=False,
        strict_reject=False,
    )
    assert res["allowed_count"] == 1
    assert res["refused_packages"] == ["com.phonepe.app"]
    assert res["explored_pages"] == 1
