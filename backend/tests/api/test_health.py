"""API tests for /v1/health/live, /v1/health/ready, and /v1/health."""
from __future__ import annotations

from unittest.mock import patch

import pytest
from httpx import ASGITransport, AsyncClient

from app.core import config as app_config


@pytest.fixture
async def client():  # type: ignore[no-untyped-def]
    from app.db.database import init_db
    from app.main import app

    await init_db()
    async with AsyncClient(transport=ASGITransport(app=app), base_url="http://test") as ac:
        yield ac


@pytest.mark.asyncio
async def test_health_live_makes_no_db_call(client: AsyncClient) -> None:
    """/v1/health/live returns 200 immediately without touching DB or external network."""
    with patch(
        "app.api.v1.health.get_session_factory",
        side_effect=AssertionError("DB must not be called on /health/live"),
    ):
        resp = await client.get("/v1/health/live")
    assert resp.status_code == 200
    assert resp.json() == {"status": "ok"}


@pytest.mark.asyncio
async def test_health_ready_ok_and_alias(client: AsyncClient) -> None:
    """/v1/health/ready and /v1/health return 200 when DB is reachable."""
    resp = await client.get("/v1/health/ready")
    assert resp.status_code == 200
    body = resp.json()
    assert body["status"] == "ok"
    assert body["degraded"] is False
    assert body["checks"]["db"] == "ok"

    alias = await client.get("/v1/health")
    assert alias.status_code == 200
    assert alias.json() == body


@pytest.mark.asyncio
async def test_health_ready_returns_200_degraded_without_groq_key(
    client: AsyncClient,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """Missing GROQ_API_KEY returns 200 with degraded=True and llm='missing_key'."""
    monkeypatch.setenv("GROQ_API_KEY", "")
    old_settings = app_config._settings
    app_config._settings = None
    try:
        resp = await client.get("/v1/health/ready")
    finally:
        app_config._settings = old_settings

    assert resp.status_code == 200
    body = resp.json()
    assert body["status"] == "degraded"
    assert body["degraded"] is True
    assert body["checks"]["db"] == "ok"
    assert body["checks"]["llm"] == "missing_key"


@pytest.mark.asyncio
async def test_health_ready_returns_503_only_when_db_is_down(client: AsyncClient) -> None:
    """/v1/health/ready returns 503 when DB check fails."""
    with patch(
        "app.api.v1.health.get_session_factory",
        side_effect=RuntimeError("db down"),
    ):
        resp = await client.get("/v1/health/ready")
    assert resp.status_code == 503
    body = resp.json()
    assert body["status"] == "down"
    assert body["checks"]["db"] == "down"
