"""Contract & unit tests for provider-agnostic app.llm package (no live network in CI)."""
from __future__ import annotations

from collections.abc import Iterator
from unittest.mock import AsyncMock, MagicMock, patch

import pytest

from app.agent.nodes.intent import IntentResult
from app.core import config as app_config
from app.llm.groq import GroqLLMClient, GroqRateLimitedError
from app.llm.schemas import to_strict_json_schema


@pytest.fixture(autouse=True)
def _groq_key(monkeypatch: pytest.MonkeyPatch) -> Iterator[None]:
    monkeypatch.setenv("GROQ_API_KEY", "test-groq-key")
    old = app_config._settings
    app_config._settings = None
    yield
    app_config._settings = old


def _mock_http_client(
    *,
    get_resp: MagicMock | None = None,
    post_resps: list[MagicMock] | None = None,
) -> MagicMock:
    client = MagicMock()
    client.__aenter__ = AsyncMock(return_value=client)
    client.__aexit__ = AsyncMock(return_value=False)
    if get_resp is not None:
        client.get = AsyncMock(return_value=get_resp)
    if post_resps is not None:
        client.post = AsyncMock(side_effect=post_resps)
    return client


def test_to_strict_json_schema_adds_additional_properties_and_nullable_types() -> None:
    raw = IntentResult.model_json_schema()
    strict = to_strict_json_schema(raw)

    assert strict["type"] == "object"
    assert strict["additionalProperties"] is False
    assert set(strict["required"]) == set(strict["properties"].keys())
    # Nullable strings become ["string", "null"]
    assert strict["properties"]["app"]["type"] == ["string", "null"]


@pytest.mark.asyncio
async def test_groq_client_uses_strict_json_schema_and_hides_reasoning_for_gpt_oss() -> None:
    post_resp = MagicMock(status_code=200)
    post_resp.json = MagicMock(
        return_value={
            "choices": [
                {
                    "message": {
                        "content": (
                            '{"intent_class":"task","app":"Instagram",'
                            '"goal":"send message","ambiguous_app":false,'
                            '"chips":[],"answer_speech":null,"answer_caption":null}'
                        )
                    }
                }
            ]
        }
    )
    client_mock = _mock_http_client(post_resps=[post_resp])
    llm = GroqLLMClient()

    with patch("app.llm.groq.httpx.AsyncClient", return_value=client_mock):
        out = await llm.structured(
            "Utterance: chat on instagram",
            IntentResult.model_json_schema(),
            tier="fast",
            reasoning_effort="low",
            system_prefix="STATIC_SYSTEM_PREFIX",
            schema_name="intent_result",
        )

    assert out is not None
    assert out["app"] == "Instagram"
    sent = client_mock.post.call_args.kwargs["json"]
    assert sent["model"] == "openai/gpt-oss-20b"
    assert sent["reasoning_effort"] == "low"
    assert sent["include_reasoning"] is False
    assert sent["response_format"]["type"] == "json_schema"
    assert sent["response_format"]["json_schema"]["strict"] is True
    assert sent["messages"][0]["content"] == "STATIC_SYSTEM_PREFIX"


@pytest.mark.asyncio
async def test_validate_models_disables_vision_cleanly_when_vision_model_absent() -> None:
    get_resp = MagicMock(status_code=200)
    get_resp.json = MagicMock(
        return_value={
            "data": [
                {"id": "openai/gpt-oss-20b"},
                {"id": "openai/gpt-oss-120b"},
            ]
        }
    )
    client_mock = _mock_http_client(get_resp=get_resp)
    llm = GroqLLMClient()

    with patch("app.llm.groq.httpx.AsyncClient", return_value=client_mock):
        state = await llm.validate_models()

    assert state.status == "ok"
    assert state.active_models["fast"] == "openai/gpt-oss-20b"
    assert state.active_models["reasoning"] == "openai/gpt-oss-120b"
    assert state.vision_enabled is False
    assert state.active_models["vision"] is None


@pytest.mark.asyncio
async def test_validate_models_uses_fallback_when_primary_missing() -> None:
    get_resp = MagicMock(status_code=200)
    get_resp.json = MagicMock(
        return_value={
            "data": [
                {"id": "openai/gpt-oss-120b"},
                {"id": "qwen/qwen3.8-27b"},
            ]
        }
    )
    client_mock = _mock_http_client(get_resp=get_resp)
    llm = GroqLLMClient()

    with patch("app.llm.groq.httpx.AsyncClient", return_value=client_mock):
        state = await llm.validate_models()

    assert state.status == "ok"
    assert state.active_models["fast"] == "openai/gpt-oss-120b"
    assert state.vision_enabled is True
    assert state.active_models["vision"] == "qwen/qwen3.8-27b"


@pytest.mark.asyncio
async def test_groq_client_rate_limit_raises_429() -> None:
    resp = MagicMock(status_code=429)
    client_mock = _mock_http_client(post_resps=[resp])
    llm = GroqLLMClient()

    with (
        patch("app.llm.groq.httpx.AsyncClient", return_value=client_mock),
        pytest.raises(GroqRateLimitedError),
    ):
        await llm.structured("test", {"type": "object"}, tier="reasoning")
