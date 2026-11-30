"""KB Phase 3 tests: admin JWT protection and Teach Mode recording merge."""
from __future__ import annotations

from fastapi.testclient import TestClient
from sqlalchemy import select

import app.db.database as db_mod
from app.core.auth import mint_admin_jwt, mint_device_jwt
from app.core.config import get_settings
from app.db.database import init_db
from app.db.models import NavDestinationRow, NavEdgeRow, NavTeachRecordingRow
from app.main import create_app
from app.nav.seed_importer import import_kb_seed


def test_teach_endpoint_auth_and_seed_merge(tmp_path) -> None:
    old_url = get_settings().database_url
    get_settings().database_url = f"sqlite+aiosqlite:///{tmp_path / 'kb_p3.db'}"
    db_mod._engine = None
    db_mod._session_factory = None
    try:
        import asyncio

        asyncio.run(init_db(drop_first=True))
        factory = db_mod.get_session_factory()

        async def _seed() -> None:
            async with factory() as db:
                await import_kb_seed(db, compute_embeddings=False)
                await db.commit()

        asyncio.run(_seed())

        payload = {
            "seed_task_id": "sys.font_size",
            "package": "com.android.settings",
            "app_version_code": 14002,
            "oem_family": "samsung",
            "os_skin": "one_ui",
            "os_build": "UP1A.231005",
            "ui_locale": "en-IN",
            "done_when_labels": ["Font size and style", "Preview"],
            "steps": [
                {
                    "index": 1,
                    "step_type": "tap",
                    "before_signature": "sig_sam_root",
                    "after_signature": "sig_sam_disp",
                    "view_id": "com.android.settings:id/display_row",
                    "content_desc": "Display",
                    "text": "Display",
                    "class_name": "list_item",
                    "region": "middle_center",
                    "postcondition_labels": ["Font size and style"],
                    "postcondition_package": "com.android.settings",
                    "locale_independent": True,
                }
            ],
        }

        with TestClient(create_app()) as client:
            # Unauthenticated -> 401
            r_no_auth = client.post("/v1/nav/teach", json=payload)
            assert r_no_auth.status_code == 401

            # Device JWT -> 403
            dev_tok, _ = mint_device_jwt("inst_test")
            r_dev = client.post(
                "/v1/nav/teach",
                headers={"Authorization": f"Bearer {dev_tok}"},
                json=payload,
            )
            assert r_dev.status_code == 403

            # Admin JWT -> 201 and merges into seed destination (keeping needs_review=True)
            admin_tok, _ = mint_admin_jwt("qa_teacher")
            r_ok = client.post(
                "/v1/nav/teach",
                headers={"Authorization": f"Bearer {admin_tok}"},
                json=payload,
            )
            assert r_ok.status_code == 201
            data = r_ok.json()
            assert data["steps_merged"] == 1
            assert data["teach_recordings_count"] == 1

            # user_types carrying typed_text must be rejected (422)
            bad_payload = {
                **payload,
                "steps": [
                    {
                        "index": 1,
                        "step_type": "user_types",
                        "before_signature": "s1",
                        "after_signature": "s2",
                        "text": "secret typed message",
                    }
                ],
            }
            r_bad = client.post(
                "/v1/nav/teach",
                headers={"Authorization": f"Bearer {admin_tok}"},
                json=bad_payload,
            )
            assert r_bad.status_code == 422

        async def _verify_db() -> None:
            async with factory() as db:
                dest = (
                    await db.execute(
                        select(NavDestinationRow).where(
                            NavDestinationRow.seed_task_id == "sys.font_size",
                            NavDestinationRow.oem == "samsung",
                        )
                    )
                ).scalars().first()
                assert dest is not None
                assert dest.needs_review is True
                assert dest.teach_recordings_count == 1
                assert dest.verified_app_version_code == 14002
                assert dest.verified_os_build == "UP1A.231005"

                recs = (await db.execute(select(NavTeachRecordingRow))).scalars().all()
                assert len(recs) == 1
                edges = (
                    await db.execute(
                        select(NavEdgeRow).where(
                            NavEdgeRow.app_id == dest.app_id,
                            NavEdgeRow.from_signature == "sig_sam_root",
                        )
                    )
                ).scalars().all()
                assert len(edges) == 1
                assert edges[0].locale_independent is True
                assert edges[0].expected_after_json is not None

        asyncio.run(_verify_db())
    finally:
        if db_mod._engine is not None:
            import asyncio

            asyncio.run(db_mod._engine.dispose())
        db_mod._engine = None
        db_mod._session_factory = None
        get_settings().database_url = old_url
