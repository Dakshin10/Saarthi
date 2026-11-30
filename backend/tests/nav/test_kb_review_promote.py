"""KB Phase 5 tests: admin review queue, 4-gate promotion rules, and recipe reconciliation."""
from __future__ import annotations

import asyncio
from datetime import UTC, datetime, timedelta

from fastapi.testclient import TestClient
from sqlalchemy import select

import app.db.database as db_mod
from app.core.auth import mint_admin_jwt, mint_device_jwt
from app.core.config import get_settings
from app.db.database import init_db
from app.db.models import NavDestinationRow
from app.main import create_app
from app.nav.reconcile import reconcile_recipes_with_kb
from app.nav.seed_importer import import_kb_seed


def test_four_gate_promotion_queue_split_reject_and_reconcile(tmp_path) -> None:
    old_url = get_settings().database_url
    old_env = get_settings().app_env
    get_settings().database_url = f"sqlite+aiosqlite:///{tmp_path / 'kb_p5.db'}"
    db_mod._engine = None
    db_mod._session_factory = None
    try:
        asyncio.run(init_db(drop_first=True))
        factory = db_mod.get_session_factory()

        async def _seed() -> tuple[str, int]:
            async with factory() as db:
                await import_kb_seed(db, compute_embeddings=False)
                await db.commit()
                dest = (
                    await db.execute(
                        select(NavDestinationRow).where(
                            NavDestinationRow.seed_task_id == "sys.font_size",
                            NavDestinationRow.oem == "samsung",
                        )
                    )
                ).scalars().first()
                assert dest is not None
                rec = await reconcile_recipes_with_kb(db)
                assert rec.seed_tasks_count == 35
                assert len(rec.legacy_recipes) >= 5
                return dest.id, rec.matched_count

        dest_id, matched_cnt = asyncio.run(_seed())
        assert matched_cnt >= 2

        admin_tok, _ = mint_admin_jwt("reviewer")
        dev_tok, _ = mint_device_jwt("inst_1")
        headers = {"Authorization": f"Bearer {admin_tok}"}

        with TestClient(create_app()) as client:
            # 1. Queue lists unverified seed candidates with blockers
            r_list = client.get("/v1/nav/candidates?oem=samsung")
            assert r_list.status_code == 200
            items = r_list.json()
            assert any(i["id"] == dest_id and len(i["promotion_blockers"]) >= 2 for i in items)

            # 2. Approve without Teach or Replay fails with 409 Conflict
            assert (
                client.post(
                    f"/v1/nav/candidates/{dest_id}/approve",
                    headers={"Authorization": f"Bearer {dev_tok}"},
                ).status_code
                == 403
            )
            r_blocked = client.post(f"/v1/nav/candidates/{dest_id}/approve", headers=headers)
            assert r_blocked.status_code == 409
            assert "Gate 1" in r_blocked.json()["detail"]

            # 3. Record Teach session -> still blocked by Gate 2 (no replay)
            r_teach = client.post(
                "/v1/nav/teach",
                headers=headers,
                json={
                    "seed_task_id": "sys.font_size",
                    "package": "com.android.settings",
                    "app_version_code": 14002,
                    "oem_family": "samsung",
                    "ui_locale": "en",
                    "steps": [
                        {
                            "index": 1,
                            "step_type": "tap",
                            "before_signature": "seed:sys.font_size:samsung:entry",
                            "after_signature": "seed:sys.font_size:samsung:done",
                            "view_id": "com.android.settings:id/display",
                            "text": "Display",
                            "postcondition_labels": ["Font size and style"],
                            "postcondition_package": "com.android.settings",
                            "locale_independent": True,
                        }
                    ],
                },
            )
            assert r_teach.status_code == 201
            r_still_blocked = client.post(
                f"/v1/nav/candidates/{dest_id}/approve", headers=headers
            )
            assert r_still_blocked.status_code == 409
            assert "Gate 2" in r_still_blocked.json()["detail"]

            # 4. Stale replay (>14 days old) still fails Gate 2
            async def _set_old_replay() -> None:
                async with factory() as db:
                    d = (
                        await db.execute(
                            select(NavDestinationRow).where(NavDestinationRow.id == dest_id)
                        )
                    ).scalar_one()
                    d.replay_pass_count = 1
                    d.last_replay_at = datetime.now(tz=UTC) - timedelta(days=20)
                    await db.commit()

            asyncio.run(_set_old_replay())
            r_old = client.post(f"/v1/nav/candidates/{dest_id}/approve", headers=headers)
            assert r_old.status_code == 409
            assert "older than 14 days" in r_old.json()["detail"]

            # 5. Fresh passing replay satisfies all 4 gates -> 200 Active
            r_ver = client.post(
                "/v1/nav/verify-results",
                headers=headers,
                json={
                    "destination_id": dest_id,
                    "package": "com.android.settings",
                    "oem_family": "samsung",
                    "ui_locale": "en",
                    "passed": True,
                    "total_duration_ms": 900,
                },
            )
            assert r_ver.status_code == 201
            r_ok = client.post(f"/v1/nav/candidates/{dest_id}/approve", headers=headers)
            assert r_ok.status_code == 200
            assert r_ok.json()["status"] == "active"
            assert r_ok.json()["needs_review"] is False

            # 6. PATCH + SPLIT + REJECT + non-prod admin UI vs prod 404
            other_id = next(i["id"] for i in items if i["id"] != dest_id)
            r_patch = client.patch(
                f"/v1/nav/candidates/{other_id}",
                headers=headers,
                json={"breadcrumb": "Settings > Updated Display"},
            )
            assert r_patch.status_code == 200
            assert r_patch.json()["breadcrumb"] == "Settings > Updated Display"

            r_split = client.post(
                f"/v1/nav/candidates/{other_id}/split",
                headers=headers,
                json={"oem": "samsung", "version_range": "OneUI7", "system_lang": "ta"},
            )
            assert r_split.status_code == 201
            split_id = r_split.json()["id"]
            r_reject = client.post(f"/v1/nav/candidates/{split_id}/reject", headers=headers)
            assert r_reject.status_code == 200
            assert r_reject.json()["status"] == "rejected"

            r_ui = client.get("/v1/nav/admin-ui", headers=headers)
            assert r_ui.status_code == 200
            assert "Saarthi KB Review Queue" in r_ui.text

            get_settings().app_env = "production"
            assert client.get("/v1/nav/admin-ui", headers=headers).status_code == 404
    finally:
        get_settings().app_env = old_env
        if db_mod._engine is not None:
            asyncio.run(db_mod._engine.dispose())
        db_mod._engine = None
        db_mod._session_factory = None
        get_settings().database_url = old_url
