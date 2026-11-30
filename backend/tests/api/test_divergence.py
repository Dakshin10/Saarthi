"""Tests for zero-PII step divergence upload (`POST /v1/sessions/{id}/divergence`)."""
from __future__ import annotations

import json
from collections.abc import AsyncIterator

import pytest
from httpx import ASGITransport, AsyncClient

from app.core.auth import mint_device_jwt
from app.db.database import get_session_factory, init_db
from app.db.models import Install, TraceLogRow
from app.db.models import Session as DbSession
from app.main import app


@pytest.fixture
async def div_client() -> AsyncIterator[tuple[AsyncClient, str, str]]:
    await init_db()
    factory = get_session_factory()
    install_id = "inst_div_test_001"
    session_id = "sess_div_test_001"
    async with factory() as db:
        if await db.get(Install, install_id) is None:
            db.add(
                Install(
                    install_id=install_id,
                    device_model="Pixel 7",
                    android_sdk=34,
                    app_version="1.0.0",
                )
            )
        if await db.get(DbSession, session_id) is None:
            db.add(
                DbSession(
                    session_id=session_id,
                    install_id=install_id,
                    entry_point="home_mic",
                )
            )
        await db.commit()

    token, _ = mint_device_jwt(install_id)
    transport = ASGITransport(app=app)
    async with AsyncClient(transport=transport, base_url="http://test") as client:
        yield client, token, session_id


@pytest.mark.asyncio
async def test_divergence_report_records_redacted_trace_and_rejects_pii(
    div_client: tuple[AsyncClient, str, str],
) -> None:
    client, token, session_id = div_client
    resp = await client.post(
        f"/v1/sessions/{session_id}/divergence",
        headers={"Authorization": f"Bearer {token}"},
        json={
            "app_package": "com.whatsapp",
            "step_id": "wa_2",
            "diverged_at_step": 1,
            "next_step_id": "wa_3",
            "screen_signature": "sig_settings_ab_test",
            "oem": "samsung",
            "app_version": "2.24.1",
        },
    )
    assert resp.status_code == 201
    body = resp.json()
    assert body["recorded"] is True
    assert body["trace_log_id"] is not None

    factory = get_session_factory()
    async with factory() as db:
        row = await db.get(TraceLogRow, body["trace_log_id"])
        assert row is not None
        assert row.status == "divergence_review"
        assert row.package == "com.whatsapp"
        assert row.oem == "samsung"
        payload = json.loads(row.steps_json)
        assert payload["step_id"] == "wa_2"
        assert payload["next_step_id"] == "wa_3"

    # PII in signature / step_id must be rejected (422)
    pii_resp = await client.post(
        f"/v1/sessions/{session_id}/divergence",
        headers={"Authorization": f"Bearer {token}"},
        json={
            "app_package": "com.whatsapp",
            "step_id": "wa_2",
            "diverged_at_step": 1,
            "screen_signature": "alice@example.com",
            "oem": "pixel",
        },
    )
    assert pii_resp.status_code == 422

    # Unowned / missing session -> 404
    missing_resp = await client.post(
        "/v1/sessions/nonexistent_sess/divergence",
        headers={"Authorization": f"Bearer {token}"},
        json={
            "app_package": "com.whatsapp",
            "step_id": "wa_1",
            "diverged_at_step": 0,
        },
    )
    assert missing_resp.status_code == 404
