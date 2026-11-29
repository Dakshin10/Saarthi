"""Phase 5 tests: plan-ahead enrichment, 2s-delayed server verify, and recovery."""
from __future__ import annotations

import asyncio
import time
from collections.abc import AsyncGenerator
from typing import Any
from unittest.mock import AsyncMock, patch

import pytest
from fastapi.testclient import TestClient

from app.agent.nodes.verify import verify_node as real_verify_node
from app.agent.session_store import InMemorySessionStore, set_session_store
from app.agent.state import SessionState
from app.core import config as app_config
from app.db.database import get_session_factory, init_db
from app.main import app
from app.nav.importer import import_all_recipes
from app.nav.planner import plan_from_nav_kb


@pytest.fixture
async def seeded_kb() -> AsyncGenerator[None, None]:
    from app.db import database as db_mod

    await init_db(drop_first=True)
    async with get_session_factory()() as db:
        await import_all_recipes(db, compute_embeddings=False)
    if db_mod._engine is not None:
        await db_mod._engine.dispose()
        db_mod._engine = None
        db_mod._session_factory = None
    yield
    await init_db(drop_first=True)
    if db_mod._engine is not None:
        await db_mod._engine.dispose()
        db_mod._engine = None
        db_mod._session_factory = None


@pytest.mark.asyncio
async def test_layer1_plan_includes_selectors_multilang_tts_url_and_signature() -> None:
    await init_db()
    async with get_session_factory()() as db:
        await import_all_recipes(db, compute_embeddings=False)
        with patch("app.nav.search.embed_text", new=AsyncMock(return_value=None)):
            res = await plan_from_nav_kb(
                db,
                query="font size",
                app_package="com.whatsapp",
                language="ta",
            )
    assert res is not None
    plan, _ = res
    assert len(plan.steps) >= 3
    for step in plan.steps:
        assert step.instructions_by_lang
        assert {"en", "ta", "hi", "ta_mixed"} <= set(step.instructions_by_lang.keys())
        assert step.tts_audio_url is not None
        assert step.tts_audio_url.endswith(".mp3")
    nav_steps = [s for s in plan.steps if s.target_selector is not None]
    assert len(nav_steps) >= 1
    assert nav_steps[0].expected_after_signature is not None
    assert len(nav_steps[0].target_selector.selectors) >= 1  # type: ignore[union-attr]


def test_fake_phone_completes_known_task_without_waiting_on_2s_delayed_server(
    seeded_kb: None,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    _ = seeded_kb
    set_session_store(InMemorySessionStore(ttl_seconds=3600))
    monkeypatch.setenv("GEMINI_API_KEY", "test-live-key")
    old_settings = app_config._settings
    app_config._settings = None

    async def _delayed_verify(state: SessionState) -> dict[str, Any]:
        await asyncio.sleep(2.0)
        return await real_verify_node(state)

    intent_mock = AsyncMock(
        return_value={
            "intent_class": "task",
            "app": "WhatsApp",
            "goal": "font size",
        }
    )

    try:
        with (
            patch("app.agent.nodes.intent.call_gemini_structured", new=intent_mock),
            patch("app.nav.search.embed_text", new=AsyncMock(return_value=None)),
            patch("app.api.v1.sessions.verify_node", new=_delayed_verify),
            TestClient(app) as client,
        ):
            reg = client.post(
                "/v1/devices/register",
                json={"app_version": "0.1.0", "android_sdk": 34, "device_model": "Pixel 7"},
            )
            assert reg.status_code == 201
            headers = {"Authorization": f"Bearer {reg.json()['device_token']}"}

            sess = client.post(
                "/v1/sessions",
                json={"entry_point": "home_mic", "ui_locale": "en-IN"},
                headers=headers,
            )
            assert sess.status_code == 201
            session_id = sess.json()["session_id"]

            with client.websocket_connect(
                f"/v1/sessions/{session_id}/stream",
                headers=headers,
            ) as ws:
                assert ws.receive_json()["type"] == "ack"

                # 1. Server sends whole Layer 1 plan in one `plan` message
                ws.send_json(
                    {
                        "type": "utterance",
                        "seq": 1,
                        "text": "WhatsApp font size",
                        "detected_language": "en",
                    }
                )
                assert ws.receive_json()["ack_seq"] == 1
                plan_msg = ws.receive_json()
                assert plan_msg["type"] == "plan"
                steps = plan_msg["plan"]["steps"]
                assert len(steps) >= 3

                # 2. Fake phone executes steps locally and reports in background while
                #    server verify_node is artificially delayed by 2.0 s per screen.
                t0 = time.monotonic()
                for idx, step in enumerate(steps, start=2):
                    ws.send_json(
                        {
                            "type": "tap_observed",
                            "seq": idx * 2 - 2,
                            "step_id": step["step_id"],
                            "element_id": "e0",
                        }
                    )
                    assert ws.receive_json()["type"] == "ack"

                    ws.send_json(
                        {
                            "type": "screen_snapshot",
                            "seq": idx * 2 - 1,
                            "step_id": step["step_id"],
                            "plan_ahead": True,
                            "screen": {
                                "snapshot_id": f"snap_{idx}",
                                "package": "com.whatsapp",
                                "screen_signature": step.get("expected_after_signature")
                                or f"sig_{idx}",
                                "elements": [],
                            },
                        }
                    )
                    ack = ws.receive_json()
                    assert ack["type"] == "ack"

                elapsed = time.monotonic() - t0
                assert elapsed < 1.5
    finally:
        set_session_store(None)
        app_config._settings = old_settings


def test_plan_ahead_deviation_triggers_async_recover_directive(
    seeded_kb: None,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    _ = seeded_kb
    set_session_store(InMemorySessionStore(ttl_seconds=3600))
    monkeypatch.setenv("GEMINI_API_KEY", "test-live-key")
    old_settings = app_config._settings
    app_config._settings = None

    intent_mock = AsyncMock(
        return_value={
            "intent_class": "task",
            "app": "WhatsApp",
            "goal": "font size",
        }
    )

    try:
        with (
            patch("app.agent.nodes.intent.call_gemini_structured", new=intent_mock),
            patch("app.nav.search.embed_text", new=AsyncMock(return_value=None)),
            TestClient(app) as client,
        ):
            reg = client.post(
                "/v1/devices/register",
                json={"app_version": "0.1.0", "android_sdk": 34, "device_model": "Pixel 7"},
            )
            headers = {"Authorization": f"Bearer {reg.json()['device_token']}"}
            session_id = client.post(
                "/v1/sessions",
                json={"entry_point": "home_mic", "ui_locale": "en-IN"},
                headers=headers,
            ).json()["session_id"]

            with client.websocket_connect(
                f"/v1/sessions/{session_id}/stream",
                headers=headers,
            ) as ws:
                assert ws.receive_json()["type"] == "ack"
                ws.send_json({"type": "utterance", "seq": 1, "text": "WhatsApp font size"})
                assert ws.receive_json()["type"] == "ack"
                assert ws.receive_json()["type"] == "plan"

                # User goes off-script into an unrelated package -> verify_node -> recover_node
                ws.send_json(
                    {
                        "type": "screen_snapshot",
                        "seq": 2,
                        "step_id": "k1",
                        "plan_ahead": True,
                        "screen": {
                            "snapshot_id": "snap_offscript",
                            "package": "com.android.launcher",
                            "screen_signature": "sig_launcher",
                            "elements": [],
                        },
                    }
                )
                assert ws.receive_json()["type"] == "ack"
                rec_msg = ws.receive_json()
                assert rec_msg["type"] == "step_directive"
                assert rec_msg["directive"]["type"] == "PROPOSE_ACTION"
    finally:
        set_session_store(None)
        app_config._settings = old_settings
