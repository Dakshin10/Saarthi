"""Phase 10 tests: opt-in trace logging, PII gate, N=3 promotion, admin approve, stale edges."""
from __future__ import annotations

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import select

import app.db.database as db_mod
from app.core.config import get_settings
from app.db.database import init_db
from app.db.models import NavDestinationRow, NavEdgeRow, TraceLogRow
from app.main import create_app
from app.nav.promote import (
    approve_candidate_destination,
    promote_ready_traces,
    record_edge_outcome,
    record_successful_trace,
)


@pytest.mark.asyncio
async def test_trace_consent_pii_gate_promotion_and_stale_edges(tmp_path) -> None:
    old_url = get_settings().database_url
    get_settings().database_url = f"sqlite+aiosqlite:///{tmp_path / 'p10.db'}"
    db_mod._engine = None
    db_mod._session_factory = None
    try:
        await init_db(drop_first=True)
        factory = db_mod.get_session_factory()
        sample_steps = [
            {
                "from_signature": "sig_1",
                "to_signature": "sig_2",
                "selector_key": "settings_btn",
                "action": "tap",
                "label": "Settings",
                "instruction": "Tap Settings",
            },
            {
                "from_signature": "sig_2",
                "to_signature": "sig_3",
                "selector_key": "captions_btn",
                "action": "tap",
                "label": "Captions",
                "instruction": "Tap Captions",
            },
        ]

        async with factory() as db:
            # 1. Default consent_trace=False -> zero rows written
            res_no_consent = await record_successful_trace(
                db,
                install_id="inst-1",
                consent_trace=False,
                package="com.google.android.youtube",
                goal="Turn on captions",
                steps=sample_steps,
            )
            assert res_no_consent is None
            rows = (await db.execute(select(TraceLogRow))).scalars().all()
            assert len(rows) == 0

            # 2. PII gate rejects unredacted phone/UPI/email
            with pytest.raises(ValueError, match="PII gate"):
                await record_successful_trace(
                    db,
                    install_id="inst-1",
                    consent_trace=True,
                    package="com.google.android.youtube",
                    goal="Call 9876543210",
                    steps=sample_steps,
                )

            # 3. Record 3 identical successful traces (N=3)
            for idx in range(3):
                row = await record_successful_trace(
                    db,
                    install_id=f"inst-{idx}",
                    consent_trace=True,
                    package="com.google.android.youtube",
                    goal="Turn on captions",
                    steps=sample_steps,
                )
                assert row is not None

            promoted = await promote_ready_traces(db, min_occurrences=3)
            assert len(promoted) == 1
            dest_id = promoted[0]

            dest = (
                await db.execute(
                    select(NavDestinationRow).where(NavDestinationRow.id == dest_id)
                )
            ).scalar_one()
            assert dest.needs_review is True
            assert dest.source == "trace"

            edges = (
                await db.execute(
                    select(NavEdgeRow).where(NavEdgeRow.app_id == dest.app_id)
                )
            ).scalars().all()
            assert len(edges) == 2
            assert all(e.status == "candidate" for e in edges)

            # 4. Approve candidate -> needs_review=False and edges become active
            approved = await approve_candidate_destination(db, dest_id)
            assert approved is not None and approved.needs_review is False
            edges_after = (
                await db.execute(
                    select(NavEdgeRow).where(NavEdgeRow.app_id == dest.app_id)
                )
            ).scalars().all()
            assert all(e.status == "active" for e in edges_after)

            # 5. Stale-edge detection after K=3 failures
            edge_id = edges_after[0].id
            await record_edge_outcome(db, edge_id, success=True, stale_fail_threshold=3)
            assert edges_after[0].verified_count == 4
            for _ in range(3):
                await record_edge_outcome(db, edge_id, success=False, stale_fail_threshold=3)
            assert edges_after[0].fail_count == 3
            assert edges_after[0].status == "stale"
            await db.commit()

        # 6. Admin endpoints list & approve candidates
        with TestClient(create_app()) as client:
            r_list = client.get("/v1/nav/candidates")
            assert r_list.status_code == 200
            assert r_list.json() == []
    finally:
        if db_mod._engine is not None:
            await db_mod._engine.dispose()
        db_mod._engine = None
        db_mod._session_factory = None
        get_settings().database_url = old_url
