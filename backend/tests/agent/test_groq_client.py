"""Unit tests for the Groq API integration client (structured JSON, text, vision, 429)."""
from __future__ import annotations

from collections.abc import Iterator
from unittest.mock import AsyncMock, MagicMock, patch

import pytest

from app.core import config as app_config
from app.integrations.groq_client import (
    GroqRateLimitedError,
    call_groq_structured,
    call_groq_text,
    call_vision_groq,
)


@pytest.fixture(autouse=True)
def _live_test_groq_key(monkeypatch: pytest.MonkeyPatch) -> Iterator[None]:
    monkeypatch.setenv("GROQ_API_KEY", "test-groq-key")
    old = app_config._settings
    app_config._settings = None
    yield
    app_config._settings = old


def _mock_async_client(responses: list[MagicMock]) -> MagicMock:
    mock_client = MagicMock()
    mock_client.__aenter__ = AsyncMock(return_value=mock_client)
    mock_client.__aexit__ = AsyncMock(return_value=False)
    mock_client.post = AsyncMock(side_effect=responses)
    return mock_client


@pytest.mark.asyncio
async def test_call_groq_structured_strips_markdown_fences_and_parses_json() -> None:
    resp = MagicMock(status_code=200)
    resp.json = MagicMock(
        return_value={
            "choices": [
                {
                    "message": {
                        "content": '```json\n{"intent_class": "task", "app": "Instagram"}\n```'
                    }
                }
            ]
        }
    )
    mock_client = _mock_async_client([resp])

    with patch("app.integrations.groq_client.httpx.AsyncClient", return_value=mock_client):
        out = await call_groq_structured("open instagram chat", {"type": "object"})

    assert out == {"intent_class": "task", "app": "Instagram"}
    post_kwargs = mock_client.post.call_args.kwargs
    assert post_kwargs["json"]["response_format"] == {"type": "json_object"}
    assert "Authorization" in post_kwargs["headers"]


@pytest.mark.asyncio
async def test_call_groq_structured_raises_rate_limited_on_429() -> None:
    resp = MagicMock(status_code=429)
    mock_client = _mock_async_client([resp])

    with (
        patch("app.integrations.groq_client.httpx.AsyncClient", return_value=mock_client),
        pytest.raises(GroqRateLimitedError),
    ):
        await call_groq_structured("open instagram", {"type": "object"})


@pytest.mark.asyncio
async def test_call_groq_structured_skips_network_when_key_missing(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    monkeypatch.setenv("GROQ_API_KEY", "")
    old_settings = app_config._settings
    app_config._settings = None
    try:
        with patch("app.integrations.groq_client.httpx.AsyncClient") as http_cls:
            res = await call_groq_structured("turn on bluetooth", {"type": "object"})
            txt = await call_groq_text("turn on bluetooth")
        assert res is None
        assert txt == ""
        http_cls.assert_not_called()
    finally:
        app_config._settings = old_settings


@pytest.mark.asyncio
async def test_call_vision_groq_maps_mark_number_to_element_id() -> None:
    content_json = (
        '{"action": "tap", "mark_number": 2, '
        '"instruction": "Tap Send", "confidence": 0.9}'
    )
    resp = MagicMock(status_code=200)
    resp.json = MagicMock(
        return_value={"choices": [{"message": {"content": content_json}}]}
    )
    mock_client = _mock_async_client([resp])

    with patch("app.integrations.groq_client.httpx.AsyncClient", return_value=mock_client):
        out = await call_vision_groq("tap send", b"jpegdata", {1: "e0", 2: "e4"})

    assert out is not None
    assert out["element_id"] == "e4"
    post_payload = mock_client.post.call_args.kwargs["json"]
    content_parts = post_payload["messages"][0]["content"]
    assert content_parts[1]["type"] == "image_url"
    assert content_parts[1]["image_url"]["url"].startswith("data:image/jpeg;base64,")
