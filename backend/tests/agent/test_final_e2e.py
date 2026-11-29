"""Phase 13 final fake-phone E2E test: Layer 1, 2, 3, sensitive halt, scam guard, & deletion."""
from __future__ import annotations

from unittest.mock import patch

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import select

import app.db.database as db_mod
from app.agent.nodes.live_agent import get_live_agent_cache, live_agent_node
from app.agent.nodes.plan import plan_node
from app.agent.nodes.safety import safety_node
from app.agent.nodes.vision_fallback import vision_fallback_node
from app.agent.schemas import Preferences
from app.agent.state import SessionState
from app.core.config import get_settings
from app.db.database import init_db
from app.db.models import Install, TraceLogRow
from app.main import create_app
from app.nav.importer import import_all_recipes


@pytest.mark.asyncio
async def test_final_fake_phone_e2e_all_paths(tmp_path) -> None:
    old_url = get_settings().database_url
    get_settings().database_url = f"sqlite+aiosqlite:///{tmp_path / 'p13_e2e.db'}"
    db_mod._engine = None
    db_mod._session_factory = None
    get_live_agent_cache().clear()

    try:
        await init_db(drop_first=True)
        factory = db_mod.get_session_factory()
        async with factory() as db:
            await import_all_recipes(db, compute_embeddings=False)
            await db.commit()

        # 1. Layer 1 KB fast-path (WhatsApp font size)
        l1_out = await plan_node(
            SessionState(
                session_id="e2e-l1",
                goal="Increase WhatsApp font size",
                app="WhatsApp",
                intent="increase_font_size",
            )
        )
        assert l1_out["plan"] is not None
        assert l1_out.get("plan_ahead") is True

        # 2. Layer 2 Live screen agent (unknown app/task)
        l2_snap = {
            "snapshot_id": "snap-l2",
            "package": "com.google.android.youtube",
            "screen_signature": "sig-l2",
            "elements": [
                {
                    "id": "e1",
                    "role": "button",
                    "text": "Captions",
                    "desc": "Captions",
                    "view_id": "id/captions",
                    "region": "middle_center",
                    "clickable": True,
                    "scrollable": False,
                    "visible": True,
                    "bounds_norm": [0.1, 0.3, 0.9, 0.4],
                }
            ],
        }
        with patch(
            "app.agent.nodes.live_agent.call_live_agent_model",
            return_value={
                "action": "tap",
                "element_id": "e1",
                "instruction": "Tap Captions",
                "confidence": 0.92,
            },
        ):
            l2_out = await live_agent_node(
                SessionState(
                    session_id="e2e-l2",
                    goal="Turn on captions",
                    snapshot=l2_snap,
                    live_agent_active=True,
                )
            )
        assert l2_out["directive"]["type"] == "GUIDE_STEP"
        assert l2_out["directive"]["target_id"] == "e1"

        # 3. Layer 3 Vision fallback (opt-in visual_fallback=True)
        with patch(
            "app.agent.nodes.vision_fallback.call_vision_gemini",
            return_value={
                "action": "tap",
                "mark_number": 1,
                "instruction": "Tap Captions",
                "confidence": 0.9,
            },
        ):
            l3_out = await vision_fallback_node(
                SessionState(
                    session_id="e2e-l3",
                    goal="Turn on captions",
                    snapshot=l2_snap,
                    prefs=Preferences(visual_fallback=True),
                ),
                image_bytes=b"blurredjpeg",
                mark_to_element_id={1: "e1"},
            )
        assert l3_out["directive"]["type"] == "GUIDE_STEP"
        assert l3_out["directive"]["target_id"] == "e1"

        # 4. Sensitive-screen halt
        sens_out = await safety_node(
            SessionState(
                session_id="e2e-sens",
                is_sensitive=True,
                sensitive_reason="PASSWORD_FIELD",
            )
        )
        assert sens_out["directive"]["type"] == "HOLD"

        # 5. Scam guard / high-risk label veto (Delete account)
        scam_snap = {
            "snapshot_id": "snap-scam",
            "package": "com.example.bank",
            "screen_signature": "sig-scam",
            "elements": [
                {
                    "id": "e1",
                    "role": "button",
                    "text": "Delete account",
                    "desc": "Delete account",
                    "view_id": "id/del",
                    "region": "bottom_center",
                    "clickable": True,
                    "scrollable": False,
                    "visible": True,
                    "bounds_norm": [0.1, 0.8, 0.9, 0.9],
                }
            ],
        }
        get_live_agent_cache().clear()
        with patch(
            "app.agent.nodes.live_agent.call_live_agent_model",
            return_value={
                "action": "tap",
                "element_id": "e1",
                "instruction": "Tap Delete account",
                "confidence": 0.95,
            },
        ):
            veto_out = await live_agent_node(
                SessionState(
                    session_id="e2e-veto",
                    goal="Remove account",
                    snapshot=scam_snap,
                    live_agent_active=True,
                )
            )
        assert veto_out["directive"]["type"] == "HOLD"

        # 6. Register device + per-device data deletion endpoint
        with TestClient(create_app()) as client:
            reg = client.post(
                "/v1/devices/register",
                json={"platform": "android", "app_version": "2.0.0"},
            )
            assert reg.status_code == 201
            token = reg.json()["device_token"]
            install_id = reg.json()["install_id"]

            del_resp = client.delete(
                "/v1/devices/me/data",
                headers={"Authorization": f"Bearer {token}"},
            )
            assert del_resp.status_code == 200
            assert del_resp.json()["deleted"] is True

        async with factory() as db:
            inst = (
                await db.execute(select(Install).where(Install.install_id == install_id))
            ).scalar_one_or_none()
            traces = (
                await db.execute(
                    select(TraceLogRow).where(TraceLogRow.install_id == install_id)
                )
            ).scalars().all()
            assert inst is None
            assert traces == []
    finally:
        if db_mod._engine is not None:
            await db_mod._engine.dispose()
        db_mod._engine = None
        db_mod._session_factory = None
        get_settings().database_url = old_url
        get_live_agent_cache().clear()
