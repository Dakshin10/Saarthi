"""P6 agent tests — intent, plan, confirm, H3/H4/J7 fallbacks, and recipe validation."""
from __future__ import annotations

import json
from pathlib import Path
from unittest.mock import AsyncMock, MagicMock, patch

import pytest

from app.agent.nodes.intent import answer_node, clarify_node, intent_node
from app.agent.nodes.plan import confirm_node, plan_node
from app.agent.schemas import Plan, Preferences
from app.agent.state import SessionState
from app.integrations.groq_client import call_groq_structured
from app.recipes.loader import load_all_recipes


def test_whatsapp_recipe_validates_against_plan_schema() -> None:
    recipes = load_all_recipes()
    assert "whatsapp.font_size.v2" in recipes
    raw = recipes["whatsapp.font_size.v2"]
    plan = Plan(
        recipe_id=raw["recipe_id"],
        goal="Increase WhatsApp font size to Large",
        app_package=raw["app_package"],
        steps=raw["steps"],
        completion_check=raw["completion_check"],
    )
    assert len(plan.steps) >= 5


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "intent_class,app,goal",
    [
        ("task", "WhatsApp", "increase font size"),
        ("explain_screen", None, None),
        ("how_to_question", None, "how to block spam"),
        ("chitchat", None, None),
        ("unsupported_sensitive", None, "read otp"),
        ("out_of_scope", None, "order food"),
    ],
)
async def test_intent_routing_classes(
    intent_class: str, app: str | None, goal: str | None
) -> None:
    state = SessionState(transcript="test utterance")
    mock_resp = {
        "intent_class": intent_class,
        "app": app,
        "goal": goal,
        "ambiguous_app": False,
        "chips": [],
    }
    with patch(
        "app.agent.nodes.intent.call_groq_structured",
        new=AsyncMock(return_value=mock_resp),
    ):
        out = await intent_node(state)
    assert out["intent_class"] == intent_class

    non_task = {
        "explain_screen",
        "how_to_question",
        "chitchat",
        "unsupported_sensitive",
        "out_of_scope",
    }
    if intent_class in non_task:
        merged = state.model_copy(update=out)
        ans = await answer_node(merged)
        assert ans["directive"]["type"] == "SPEAK"


@pytest.mark.asyncio
async def test_ambiguous_app_asks_with_chips_j7() -> None:
    """'phone-la ezhuthu perusa' (no app) -> ASK with chips (J7)."""
    state = SessionState(transcript="phone-la ezhuthu perusa pannanum")
    mock_resp = {
        "intent_class": "task",
        "app": None,
        "goal": "increase font size",
        "ambiguous_app": True,
        "chips": ["WhatsApp", "Phone Settings"],
    }
    with patch(
        "app.agent.nodes.intent.call_groq_structured",
        new=AsyncMock(return_value=mock_resp),
    ):
        out = await intent_node(state)
    assert out["directive"]["type"] == "ASK"
    assert len(out["directive"]["chips"]) >= 2


@pytest.mark.asyncio
async def test_invalid_json_retries_once_then_safe_ask_h4(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """Invalid JSON from mocked Groq -> one retry with error -> safe ASK if still invalid (H4)."""
    from app.core import config as app_config

    monkeypatch.setenv("GROQ_API_KEY", "test-groq-key")
    old_settings = app_config._settings
    app_config._settings = None

    bad_resp_1 = MagicMock(status_code=200)
    bad_resp_1.json = MagicMock(
        return_value={"choices": [{"message": {"content": "NOT JSON {{{"}}]}
    )
    bad_resp_2 = MagicMock(status_code=200)
    bad_resp_2.json = MagicMock(
        return_value={"choices": [{"message": {"content": "STILL NOT JSON"}}]}
    )
    post_mock = AsyncMock(side_effect=[bad_resp_1, bad_resp_2])
    mock_client = MagicMock()
    mock_client.__aenter__ = AsyncMock(return_value=mock_client)
    mock_client.__aexit__ = AsyncMock(return_value=False)
    mock_client.post = post_mock

    try:
        with patch("app.integrations.groq_client.httpx.AsyncClient", return_value=mock_client):
            res = await call_groq_structured("test prompt", {})
    finally:
        app_config._settings = old_settings

    assert res is None
    assert post_mock.call_count == 2
    # Retry prompt includes the error
    second_call_kwargs = post_mock.call_args_list[1].kwargs
    messages = second_call_kwargs["json"]["messages"]
    assert "not valid JSON" in messages[-1]["content"]

    # When intent_node receives None, it returns a safe ASK
    state = SessionState(transcript="help me")
    with patch(
        "app.agent.nodes.intent.call_groq_structured",
        new=AsyncMock(return_value=None),
    ):
        out = await intent_node(state)
    assert out["directive"]["type"] == "ASK"


@pytest.mark.asyncio
async def test_timeout_preserves_state_and_returns_graceful_speak_h3() -> None:
    """Timeout from mocked Groq -> graceful SPEAK; task state preserved (H3)."""
    state = SessionState(
        session_id="sess_1",
        transcript="Open some custom unindexed app",
        app="UnindexedApp",
        goal="do custom task",
        current_step=2,
    )
    with (
        patch("app.agent.nodes.plan.plan_from_nav_kb", new=AsyncMock(return_value=None)),
        patch("app.agent.nodes.plan.call_groq_structured", new=AsyncMock(return_value=None)),
    ):
        out = await plan_node(state)

    assert out["directive"]["type"] == "SPEAK"
    # Existing task state fields are untouched
    assert state.current_step == 2
    assert state.app == "UnindexedApp"


@pytest.mark.asyncio
async def test_confirm_skips_echo_for_single_step_or_echo_disabled() -> None:
    """Single-step request skips echo; echo_enabled=false skips echo."""
    raw = json.loads(
        (
            Path(__file__).resolve().parent.parent.parent
            / "app"
            / "recipes"
            / "whatsapp"
            / "font_size_v2.json"
        ).read_text(encoding="utf-8")
    )
    multi_plan = Plan(
        recipe_id=raw["recipe_id"],
        goal="Increase WhatsApp font size",
        app_package=raw["app_package"],
        steps=raw["steps"],
        completion_check=raw["completion_check"],
    ).model_dump()

    # 1. Multi-step + echo_enabled=True -> CONFIRM_INTENT
    s1 = SessionState(app="WhatsApp", plan=multi_plan, prefs=Preferences(echo_enabled=True))
    out1 = await confirm_node(s1)
    assert out1["directive"]["type"] == "CONFIRM_INTENT"

    # 2. Multi-step + echo_enabled=False -> skips echo (PROPOSE_ACTION / GUIDE_STEP)
    s2 = SessionState(app="WhatsApp", plan=multi_plan, prefs=Preferences(echo_enabled=False))
    out2 = await confirm_node(s2)
    assert out2["directive"]["type"] != "CONFIRM_INTENT"

    # 3. Single-step + echo_enabled=True -> skips echo
    single_plan = Plan(
        goal="Open WhatsApp",
        app_package="com.whatsapp",
        steps=[raw["steps"][0]],
        completion_check=raw["completion_check"],
    ).model_dump()
    s3 = SessionState(app="WhatsApp", plan=single_plan, prefs=Preferences(echo_enabled=True))
    out3 = await confirm_node(s3)
    assert out3["directive"]["type"] != "CONFIRM_INTENT"


@pytest.mark.asyncio
async def test_clarify_node_returns_ask() -> None:
    out = await clarify_node(SessionState())
    assert out["directive"]["type"] == "ASK"
