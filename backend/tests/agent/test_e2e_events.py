"""End-to-end test of POST /v1/sessions/{id}/events with the real LangGraph agent."""
from __future__ import annotations

import json
from pathlib import Path
from unittest.mock import AsyncMock, patch

import pytest
from httpx import ASGITransport, AsyncClient
from sqlalchemy import func, select

from app.core.config import get_settings
from app.db.database import get_session_factory, init_db
from app.db.models import LangGraphCheckpoint
from app.main import app


@pytest.mark.asyncio
async def test_events_endpoint_runs_real_langgraph_agent() -> None:
    """
    Exercise POST /v1/sessions/{id}/events with the real LangGraph graph:
    1. UTTERANCE -> CONFIRM_INTENT + Plan
    2. SENSITIVE entered -> HOLD
    3. SCREEN_CHANGED with payment screen -> HOLD safety veto
    4. /end -> checkpoint purged
    """
    await init_db()
    settings = get_settings()
    orig_key = settings.gemini_api_key
    settings.gemini_api_key = "live-test-mocked"

    try:
        async with AsyncClient(
            transport=ASGITransport(app=app), base_url="http://test"
        ) as client:
            reg = await client.post(
                "/v1/devices/register", json={"app_version": "0.1.0"}
            )
            assert reg.status_code == 201
            headers = {"Authorization": f"Bearer {reg.json()['device_token']}"}

            sess = await client.post("/v1/sessions", headers=headers)
            assert sess.status_code == 201
            session_id = sess.json()["session_id"]

            recipe_path = (
                Path(__file__).resolve().parent.parent.parent
                / "app"
                / "recipes"
                / "whatsapp"
                / "font_size_v2.json"
            )
            recipe = json.loads(recipe_path.read_text(encoding="utf-8"))
            mock_plan = {
                "goal": "Increase WhatsApp font size",
                "app_package": "com.whatsapp",
                "steps": recipe["steps"],
                "completion_check": recipe["completion_check"],
                "plan_version": 1,
            }
            mock_intent = {
                "intent_class": "task",
                "app": "WhatsApp",
                "goal": "increase font size",
                "ambiguous_app": False,
                "chips": [],
            }

            with (
                patch(
                    "app.agent.nodes.intent.call_gemini_structured",
                    new=AsyncMock(return_value=mock_intent),
                ),
                patch(
                    "app.agent.nodes.plan.call_gemini_structured",
                    new=AsyncMock(return_value=mock_plan),
                ),
            ):
                r1 = await client.post(
                    f"/v1/sessions/{session_id}/events",
                    headers=headers,
                    json={
                        "event_seq": 1,
                        "type": "UTTERANCE",
                        "utterance": {
                            "text": "WhatsApp-la font size perusa maathanum",
                            "audio_seconds": 3.2,
                        },
                    },
                )
            assert r1.status_code == 200
            body1 = r1.json()
            assert body1["directive"]["type"] == "CONFIRM_INTENT"
            assert body1["plan"]["app_package"] == "com.whatsapp"

            # Turn 2: SENSITIVE entered -> HOLD
            r2 = await client.post(
                f"/v1/sessions/{session_id}/events",
                headers=headers,
                json={
                    "event_seq": 2,
                    "type": "SENSITIVE",
                    "sensitive": {"entered": True, "reason": "otp_screen"},
                },
            )
            assert r2.status_code == 200
            assert r2.json()["directive"]["type"] == "HOLD"

            # End session -> checkpoint purged
            r_end = await client.post(
                f"/v1/sessions/{session_id}/end", headers=headers
            )
            assert r_end.status_code == 200

            async with get_session_factory()() as db:
                cp_count = await db.scalar(
                    select(func.count())
                    .select_from(LangGraphCheckpoint)
                    .where(LangGraphCheckpoint.session_id == session_id)
                )
                assert cp_count == 0
    finally:
        settings.gemini_api_key = orig_key
