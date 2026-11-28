"""Comprehensive P3 API tests covering all P3 exit-gate checks."""
from __future__ import annotations

from datetime import UTC, datetime, timedelta
from unittest.mock import AsyncMock, patch

import pytest
from httpx import ASGITransport, AsyncClient
from jose import jwt
from sqlalchemy import func, select

from app.core.config import get_settings
from app.db.database import get_session_factory, init_db
from app.db.models import (
    Install,
    LangGraphCheckpoint,
    Preference,
    Session,
    StepEvent,
    UsageVoice,
)
from app.main import app


@pytest.fixture
async def client():  # type: ignore[no-untyped-def]
    await init_db()
    async with AsyncClient(transport=ASGITransport(app=app), base_url="http://test") as ac:
        yield ac


async def _register(client: AsyncClient) -> tuple[str, dict[str, str]]:
    resp = await client.post(
        "/v1/devices/register",
        json={
            "app_version": "0.1.0",
            "android_sdk": 34,
            "device_model": "Pixel 7",
            "locale": "ta-IN",
        },
    )
    assert resp.status_code == 201
    data = resp.json()
    headers = {"Authorization": f"Bearer {data['device_token']}"}
    return data["install_id"], headers


@pytest.mark.asyncio
async def test_happy_path_lifecycle(client: AsyncClient) -> None:
    """register -> token -> session -> event -> end -> delete."""
    install_id, headers = await _register(client)

    # 1. Mint voice token (mocking Wispr upstream)
    with patch(
        "app.api.v1.voice.mint_client_token",
        new=AsyncMock(
            return_value={
                "ws_url": "wss://platform-api.wisprflow.ai/api/v1/dash/client_ws",
                "token": "wispr-jwt-123",
                "expires_at": "2026-11-28T10:15:00Z",
            }
        ),
    ):
        tok_resp = await client.post("/v1/voice/token", headers=headers)
        assert tok_resp.status_code == 200
        assert tok_resp.json()["token"] == "wispr-jwt-123"

    # 2. Preferences GET + PUT
    pref_get = await client.get("/v1/preferences", headers=headers)
    assert pref_get.status_code == 200
    assert pref_get.json()["language"] == "ta_mixed"

    pref_put = await client.put(
        "/v1/preferences",
        headers=headers,
        json={
            "language": "ta",
            "caption_script": "tamil",
            "speech_rate": 0.75,
            "guidance_mode": "step_by_step",
            "echo_enabled": False,
            "visual_fallback": False,
            "share_contact_names": False,
        },
    )
    assert pref_put.status_code == 200
    assert pref_put.json()["speech_rate"] == 0.75

    # 3. Create session
    sess_resp = await client.post(
        "/v1/sessions", headers=headers, json={"entry_point": "home_mic"}
    )
    assert sess_resp.status_code == 201
    session_id = sess_resp.json()["session_id"]

    # 4. Send UTTERANCE event
    ev_resp = await client.post(
        f"/v1/sessions/{session_id}/events",
        headers=headers,
        json={
            "event_seq": 1,
            "type": "UTTERANCE",
            "utterance": {"text": "WhatsApp-la font size perusa maathanum"},
        },
    )
    assert ev_resp.status_code == 200
    assert ev_resp.json()["directive"]["type"] == "CONFIRM_INTENT"

    # 5. End session — leaves no checkpoint rows
    end_resp = await client.post(f"/v1/sessions/{session_id}/end", headers=headers)
    assert end_resp.status_code == 200
    async with get_session_factory()() as db:
        cp_count = await db.scalar(
            select(func.count())
            .select_from(LangGraphCheckpoint)
            .where(LangGraphCheckpoint.session_id == session_id)
        )
        assert cp_count == 0

    # 6. Delete device — calls Wispr revoke and removes all rows
    with patch("app.api.v1.devices.revoke_client_token", new=AsyncMock()) as mock_revoke:
        del_resp = await client.delete("/v1/devices/me", headers=headers)
        assert del_resp.status_code == 200
        assert del_resp.json()["deleted"] is True
        mock_revoke.assert_awaited_once_with(install_id)

    async with get_session_factory()() as db:
        assert (
            await db.scalar(
                select(func.count())
                .select_from(Install)
                .where(Install.install_id == install_id)
            )
            == 0
        )
        assert (
            await db.scalar(
                select(func.count())
                .select_from(Preference)
                .where(Preference.install_id == install_id)
            )
            == 0
        )
        assert (
            await db.scalar(
                select(func.count())
                .select_from(Session)
                .where(Session.install_id == install_id)
            )
            == 0
        )
        assert (
            await db.scalar(
                select(func.count())
                .select_from(UsageVoice)
                .where(UsageVoice.install_id == install_id)
            )
            == 0
        )


@pytest.mark.asyncio
async def test_auth_missing_or_expired_jwt(client: AsyncClient) -> None:
    """Missing/expired device JWT -> 401 TOKEN_EXPIRED."""
    # Missing
    resp = await client.get("/v1/preferences")
    assert resp.status_code == 401
    assert resp.json()["error"]["code"] == "TOKEN_EXPIRED"

    # Expired
    settings = get_settings()
    expired_time = datetime.now(tz=UTC) - timedelta(days=1)
    bad_jwt = jwt.encode(
        {"sub": "inst_fake", "exp": int(expired_time.timestamp())},
        settings.jwt_secret,
        algorithm=settings.jwt_algorithm,
    )
    resp2 = await client.get(
        "/v1/preferences", headers={"Authorization": f"Bearer {bad_jwt}"}
    )
    assert resp2.status_code == 401
    assert resp2.json()["error"]["code"] == "TOKEN_EXPIRED"


@pytest.mark.asyncio
async def test_voice_token_rate_limit(client: AsyncClient) -> None:
    """61st token mint in a day -> 429 RATE_LIMITED."""
    install_id, headers = await _register(client)

    # Pre-seed usage_voice at 60 mints for today
    today = datetime.now(tz=UTC).strftime("%Y-%m-%d")
    async with get_session_factory()() as db:
        db.add(
            UsageVoice(
                install_id=install_id,
                day=today,
                seconds=0,
                utterances=0,
                token_mints=60,
            )
        )
        await db.commit()

    resp = await client.post("/v1/voice/token", headers=headers)
    assert resp.status_code == 429
    assert resp.json()["error"]["code"] == "RATE_LIMITED"


@pytest.mark.asyncio
async def test_event_seq_idempotency_and_stale(client: AsyncClient) -> None:
    """Same event_seq twice -> identical response, one DB write; lower -> 409."""
    _install_id, headers = await _register(client)
    sess_resp = await client.post("/v1/sessions", headers=headers)
    session_id = sess_resp.json()["session_id"]

    payload = {
        "event_seq": 5,
        "type": "UTTERANCE",
        "utterance": {"text": "Font size"},
    }
    r1 = await client.post(
        f"/v1/sessions/{session_id}/events", headers=headers, json=payload
    )
    r2 = await client.post(
        f"/v1/sessions/{session_id}/events", headers=headers, json=payload
    )
    assert r1.status_code == 200
    assert r2.status_code == 200
    assert r1.json() == r2.json()

    # Verify only ONE StepEvent row was written for this session
    async with get_session_factory()() as db:
        count = await db.scalar(select(func.count()).select_from(StepEvent))
        # Check specifically that r2 didn't add a second event after r1
        # (other tests may add StepEvents, so send seq=6 and verify delta == 1)
        before = count or 0

    r3 = await client.post(
        f"/v1/sessions/{session_id}/events",
        headers=headers,
        json={"event_seq": 6, "type": "CONTROL", "control": {"command": "YES"}},
    )
    assert r3.status_code == 200
    r3_dup = await client.post(
        f"/v1/sessions/{session_id}/events",
        headers=headers,
        json={"event_seq": 6, "type": "CONTROL", "control": {"command": "YES"}},
    )
    assert r3_dup.json() == r3.json()

    async with get_session_factory()() as db:
        after = await db.scalar(select(func.count()).select_from(StepEvent)) or 0
        assert after - before == 1

    # Lower event_seq -> 409 STALE_EVENT
    r_stale = await client.post(
        f"/v1/sessions/{session_id}/events", headers=headers, json=payload
    )
    assert r_stale.status_code == 409
    assert r_stale.json()["error"]["code"] == "STALE_EVENT"


@pytest.mark.asyncio
async def test_recover_endpoint_returns_deterministic_recovery_directive(
    client: AsyncClient,
) -> None:
    """POST /sessions/{id}/recover diagnoses missing target via recover_node."""
    _install_id, headers = await _register(client)
    sess_resp = await client.post("/v1/sessions", headers=headers)
    session_id = sess_resp.json()["session_id"]

    resp = await client.post(
        f"/v1/sessions/{session_id}/recover",
        headers=headers,
        json={
            "event_seq": 1,
            "step_id": "s2",
            "expected_package": "com.whatsapp",
            "language": "en",
            "screen": {
                "snapshot_id": "snap_missing",
                "package": "com.android.launcher",
                "elements": [],
            },
        },
    )
    assert resp.status_code == 200
    body = resp.json()
    assert body["directive"]["type"] in ("PROPOSE_ACTION", "SPEAK", "ASK")
