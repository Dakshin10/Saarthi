"""Phase 3 tests: Cloud neural TTS caching, Wispr token URL, and quick-reply fast path."""
from __future__ import annotations

import hashlib
from pathlib import Path
from unittest.mock import AsyncMock, patch

import pytest
from httpx import ASGITransport, AsyncClient

from app.agent.nodes.intent import intent_node, match_quick_reply
from app.agent.state import SessionState
from app.core import config as app_config
from app.db.database import init_db
from app.integrations.tts import (
    CloudNeuralTtsService,
    LocalObjectTtsCache,
    set_tts_service,
    tts_cache_key,
)
from app.main import app


class _FakeTtsProvider:
    def __init__(self, payload: bytes = b"ID3FAKE_MP3_BYTES") -> None:
        self.payload = payload
        self.calls: list[dict[str, object]] = []

    async def synthesize(
        self, *, text: str, language_code: str, voice: str, speech_rate: float
    ) -> bytes:
        self.calls.append(
            {
                "text": text,
                "language_code": language_code,
                "voice": voice,
                "speech_rate": speech_rate,
            }
        )
        return self.payload


def test_tts_cache_key_is_sha256_of_language_voice_and_text() -> None:
    expected = hashlib.sha256(b"ta:ta-IN-Neural2-A:Tap Settings").hexdigest()
    assert tts_cache_key("ta", "ta-IN-Neural2-A", "Tap Settings") == expected
    assert tts_cache_key("hi", "hi-IN-Neural2-A", "Tap Settings") != expected


@pytest.mark.asyncio
async def test_cloud_tts_caches_audio_and_serves_over_http(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setenv("TTS_CACHE_DIR", str(tmp_path))
    monkeypatch.setenv("TTS_CDN_BASE_URL", "http://test/v1/voice/tts")
    old_settings = app_config._settings
    app_config._settings = None

    provider = _FakeTtsProvider(b"MP3_TEST_CLIP")
    cache = LocalObjectTtsCache(tmp_path, "http://test/v1/voice/tts")
    service = CloudNeuralTtsService(provider=provider, cache=cache)
    set_tts_service(service)

    try:
        await init_db()
        async with AsyncClient(transport=ASGITransport(app=app), base_url="http://test") as client:
            reg = await client.post(
                "/v1/devices/register",
                json={"app_version": "0.1.0", "android_sdk": 34, "device_model": "Pixel 7"},
            )
            assert reg.status_code == 201
            headers = {"Authorization": f"Bearer {reg.json()['device_token']}"}

            # First synthesis misses cache and calls provider once
            r1 = await client.post(
                "/v1/voice/tts",
                json={"text": "Tap on Settings", "language": "en"},
                headers=headers,
            )
            assert r1.status_code == 200
            d1 = r1.json()
            assert d1["cached"] is False
            assert d1["speech_rate"] == 0.85
            assert len(provider.calls) == 1

            # Second identical request hits cache without calling provider
            r2 = await client.post(
                "/v1/voice/tts",
                json={"text": "Tap on Settings", "language": "en"},
                headers=headers,
            )
            assert r2.status_code == 200
            assert r2.json()["cached"] is True
            assert r2.json()["cache_key"] == d1["cache_key"]
            assert len(provider.calls) == 1

            # Cached MP3 is served with immutable CDN cache headers
            audio_resp = await client.get(f"/v1/voice/tts/{d1['cache_key']}.mp3")
            assert audio_resp.status_code == 200
            assert audio_resp.content == b"MP3_TEST_CLIP"
            assert "immutable" in audio_resp.headers["cache-control"]
    finally:
        set_tts_service(None)
        app_config._settings = old_settings


@pytest.mark.asyncio
async def test_voice_token_returns_client_auth_wispr_ws_url() -> None:
    await init_db()
    with patch(
        "app.api.v1.voice.mint_client_token",
        new=AsyncMock(return_value={"token": "wispr_short_tok"}),
    ):
        async with AsyncClient(transport=ASGITransport(app=app), base_url="http://test") as client:
            reg = await client.post(
                "/v1/devices/register",
                json={"app_version": "0.1.0", "android_sdk": 34, "device_model": "Pixel 7"},
            )
            headers = {"Authorization": f"Bearer {reg.json()['device_token']}"}
            tok_resp = await client.post("/v1/voice/token", headers=headers)
            assert tok_resp.status_code == 200
            data = tok_resp.json()
            assert data["ws_url"] == "wss://platform-api.wisprflow.ai/api/v1/dash/ws"
            assert data["token"] == "wispr_short_tok"
            assert set(data["languages"]) >= {"ta", "hi", "en"}


@pytest.mark.asyncio
@pytest.mark.parametrize(
    ("utterance", "expected_cmd"),
    [
        ("aama", "YES"),
        ("haan", "YES"),
        ("yes", "YES"),
        ("illa", "NO"),
        ("nahin", "NO"),
        ("no", "NO"),
        ("repeat", "REPEAT"),
        ("stop", "STOP"),
    ],
)
async def test_quick_replies_skip_llm(utterance: str, expected_cmd: str) -> None:
    assert match_quick_reply(utterance) == expected_cmd
    llm_mock = AsyncMock()
    with patch("app.agent.nodes.intent.call_gemini_structured", new=llm_mock):
        out = await intent_node(SessionState(session_id="s1", transcript=utterance))
    assert out["control_command"] == expected_cmd
    assert llm_mock.await_count == 0
    assert match_quick_reply("no, I meant Instagram") is None
