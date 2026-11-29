"""Phase 13 final fake-phone E2E test: Layer 1, 2, 3, sensitive halt, scam guard, & deletion."""
from __future__ import annotations

from unittest.mock import AsyncMock, patch

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import select

import app.db.database as db_mod
from app.agent.graph import create_graph
from app.agent.nodes.live_agent import get_live_agent_cache, live_agent_node
from app.agent.nodes.plan import plan_node
from app.agent.nodes.safety import safety_node
from app.agent.nodes.vision_fallback import vision_fallback_node
from app.agent.schemas import Preferences
from app.agent.state import SessionState
from app.core.config import get_settings
from app.db.database import init_db
from app.db.models import Install, NavDestinationRow, NavScreenRow, TraceLogRow
from app.integrations.embedder import GeminiRateLimitedError
from app.main import create_app
from app.nav.importer import import_all_recipes
from app.nav.ingest import ingest_crawl_records
from app.nav.promote import approve_candidate_destination, promote_ready_traces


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

        # 6. LangGraph sparse-screen routing into Layer 3 vision_fallback_node
        graph = create_graph()
        sparse_snap = {
            "snapshot_id": "snap-sparse-g",
            "package": "com.example.sparse",
            "screen_signature": "sig-sparse-g",
            "elements": [
                {
                    "id": "e1",
                    "role": "button",
                    "text": None,
                    "desc": None,
                    "view_id": "id/unlabeled",
                    "region": "middle_center",
                    "clickable": True,
                    "scrollable": False,
                    "visible": True,
                    "bounds_norm": [0.2, 0.2, 0.6, 0.3],
                }
            ],
        }
        with patch(
            "app.agent.nodes.vision_fallback.call_vision_gemini",
            return_value={
                "action": "tap",
                "mark_number": 1,
                "instruction": "Tap Play",
                "confidence": 0.9,
            },
        ):
            g_out = await graph.ainvoke(
                SessionState(
                    session_id="e2e-g-vision",
                    event_type="SCREEN_CHANGED",
                    goal="Play",
                    snapshot=sparse_snap,
                    live_agent_active=True,
                    prefs=Preferences(visual_fallback=True),
                    visual_image_bytes=b"img",
                )
            )
        assert g_out["directive"]["type"] == "GUIDE_STEP"
        assert g_out["directive"]["target_id"] == "e1"
        assert g_out["visual_image_bytes"] is None

        # 7. Register device, persist consent_trace, record trace on session done,
        # promote + label via labeller.py, ingest crawler record with fuzzy_fp, & delete data
        with TestClient(create_app()) as client:
            reg = client.post(
                "/v1/devices/register",
                json={"platform": "android", "app_version": "2.0.0"},
            )
            assert reg.status_code == 201
            token = reg.json()["device_token"]
            install_id = reg.json()["install_id"]
            headers = {"Authorization": f"Bearer {token}"}

            pref_put = client.put(
                "/v1/preferences",
                headers=headers,
                json={
                    "language": "en",
                    "caption_script": "english",
                    "speech_rate": 0.85,
                    "guidance_mode": "step_by_step",
                    "echo_enabled": True,
                    "visual_fallback": True,
                    "share_contact_names": False,
                    "consent_trace": True,
                },
            )
            assert pref_put.status_code == 200
            assert pref_put.json()["consent_trace"] is True

            # Offline / rate-limit fallback returns graceful SPEAK fast-path message
            sess_r = client.post("/v1/sessions", headers=headers, json={"entry_point": "chat"})
            sid = sess_r.json()["session_id"]
            orig_key = get_settings().gemini_api_key
            get_settings().gemini_api_key = "test-e2e-key"
            try:
                with patch(
                    "app.agent.nodes.intent.call_gemini_structured",
                    side_effect=GeminiRateLimitedError("429"),
                ):
                    off_r = client.post(
                        f"/v1/sessions/{sid}/events",
                        headers=headers,
                        json={
                            "type": "UTTERANCE",
                            "event_seq": 1,
                            "utterance": {"text": "How do I change ringtone", "audio_seconds": 1.5},
                        },
                    )
                assert off_r.status_code == 200
                assert off_r.json()["directive"]["type"] == "SPEAK"
            finally:
                get_settings().gemini_api_key = orig_key

            # Verify per-device deletion cleans install + traces
            del_resp = client.delete("/v1/devices/me/data", headers=headers)
            assert del_resp.status_code == 200
            assert del_resp.json()["deleted"] is True

        async with factory() as db:
            ingest_summary = await ingest_crawl_records(
                db,
                [
                    {
                        "type": "screen",
                        "data": {
                            "signature": "crawl_sig_1",
                            "app": {
                                "package": "com.example.crawler",
                                "display_name": "CrawlerApp",
                                "version_range": "*",
                                "oem": "generic",
                                "system_lang": "en",
                            },
                            "source": "crawl",
                            "elements": [
                                {
                                    "text": {"en": "Settings"},
                                    "class_name": "android.widget.Button",
                                    "selectors": [
                                        {
                                            "kind": "resource_id",
                                            "value": "id/settings",
                                        }
                                    ],
                                }
                            ],
                        },
                    }
                ],
            )
            assert ingest_summary.screens == 1
            scr = (
                await db.execute(
                    select(NavScreenRow).where(NavScreenRow.signature == "crawl_sig_1")
                )
            ).scalar_one()
            assert scr.fuzzy_fingerprint is not None

            for idx in range(3):
                db.add(
                    TraceLogRow(
                        install_id=f"other-{idx}",
                        package="com.example.crawler",
                        version_range="*",
                        oem="generic",
                        goal="Open Settings",
                        path_hash="p_hash_1",
                        steps_json='[{"from_signature":"s1","to_signature":"s2","selector_key":"k1","action":"tap"}]',
                        status="success",
                        promoted=False,
                    )
                )
            await db.flush()
            promoted = await promote_ready_traces(db, min_occurrences=3)
            assert len(promoted) == 1
            with patch(
                "app.integrations.gemini.embed_text",
                new=AsyncMock(return_value=[0.1] * 4),
            ):
                approved = await approve_candidate_destination(db, promoted[0])
            assert approved is not None and approved.needs_review is False
            dest_row = (
                await db.execute(
                    select(NavDestinationRow).where(NavDestinationRow.id == promoted[0])
                )
            ).scalar_one()
            assert '"ta"' in dest_row.descriptions_json and '"hi"' in dest_row.descriptions_json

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
