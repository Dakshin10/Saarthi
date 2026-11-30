"""POST /v1/voice/transcribe: Groq Whisper STT proxy."""
from __future__ import annotations

import struct
from unittest.mock import AsyncMock, patch

import pytest
from httpx import ASGITransport, AsyncClient

from app.db.database import init_db
from app.integrations.groq_stt import SttUnavailableError, Transcript
from app.main import app


def _wav(seconds: float = 0.5) -> bytes:
    pcm = b"\x00\x00" * int(16_000 * seconds)
    header = b"RIFF" + struct.pack("<I", 36 + len(pcm)) + b"WAVEfmt " + struct.pack(
        "<IHHIIHH", 16, 1, 1, 16_000, 32_000, 2, 16) + b"data" + struct.pack("<I", len(pcm))
    return header + pcm


@pytest.fixture
async def client():  # type: ignore[no-untyped-def]
    await init_db()
    async with AsyncClient(transport=ASGITransport(app=app), base_url="http://test") as ac:
        yield ac


async def _headers(client: AsyncClient) -> dict[str, str]:
    resp = await client.post("/v1/devices/register", json={
        "app_version": "0.1.0", "android_sdk": 34, "device_model": "Pixel 7", "locale": "en-IN",
    })
    return {"Authorization": f"Bearer {resp.json()['device_token']}"}


@pytest.mark.asyncio
async def test_transcribe_returns_text(client: AsyncClient) -> None:
    headers = await _headers(client)
    fake = AsyncMock(return_value=Transcript(text="how to call on whatsapp", language="english"))
    with patch("app.api.v1.voice.transcribe_wav", fake):
        resp = await client.post("/v1/voice/transcribe?language=en", content=_wav(),
                                 headers={**headers, "Content-Type": "audio/wav"})
    assert resp.status_code == 200
    assert resp.json()["text"] == "how to call on whatsapp"
    assert fake.await_args.kwargs["language"] == "en"


@pytest.mark.asyncio
async def test_transcribe_rejects_non_wav(client: AsyncClient) -> None:
    headers = await _headers(client)
    resp = await client.post("/v1/voice/transcribe", content=b"not audio at all" * 10,
                             headers=headers)
    assert resp.status_code == 400


@pytest.mark.asyncio
async def test_transcribe_requires_auth(client: AsyncClient) -> None:
    resp = await client.post("/v1/voice/transcribe", content=_wav())
    assert resp.status_code in (401, 403)


@pytest.mark.asyncio
async def test_transcribe_upstream_failure_is_503(client: AsyncClient) -> None:
    headers = await _headers(client)
    with patch("app.api.v1.voice.transcribe_wav", AsyncMock(side_effect=SttUnavailableError("x"))):
        resp = await client.post("/v1/voice/transcribe", content=_wav(), headers=headers)
    assert resp.status_code in (502, 503)
