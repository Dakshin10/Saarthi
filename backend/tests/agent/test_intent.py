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
from app.integrations.gemini import call_gemini_structured
from app.recipes.loader import find_recipe, load_all_recipes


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


def test_find_recipe_matches_multi_word_phrases() -> None:
    settings_recipe = find_recipe(
        ["Make", "phone", "text", "size", "bigger"],
        app_package="com.android.settings",
    )
    assert settings_recipe is not None
    assert settings_recipe["recipe_id"] == "settings.display_font_size.v1"

    wa_recipe = find_recipe(
        ["WhatsApp", "font", "size"],
        app_package="com.whatsapp",
    )
    assert wa_recipe is not None
    assert wa_recipe["recipe_id"] == "whatsapp.font_size.v2"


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
        "app.agent.nodes.intent.call_gemini_structured",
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
        "app.agent.nodes.intent.call_gemini_structured",
        new=AsyncMock(return_value=mock_resp),
    ):
        out = await intent_node(state)
    assert out["directive"]["type"] == "ASK"
    assert len(out["directive"]["chips"]) >= 2


@pytest.mark.asyncio
async def test_invalid_json_retries_once_then_safe_ask_h4() -> None:
    """Invalid JSON from mocked Gemini -> one retry with error -> safe ASK if still invalid (H4)."""
    bad_resp_1 = MagicMock(text="NOT JSON {{{")
    bad_resp_2 = MagicMock(text="STILL NOT JSON")
    mock_model = MagicMock()
    mock_model.generate_content = MagicMock(side_effect=[bad_resp_1, bad_resp_2])

    with patch("google.generativeai.configure"), patch(
        "google.generativeai.GenerativeModel", return_value=mock_model
    ), patch("google.generativeai.GenerationConfig"):
        res = await call_gemini_structured("test prompt", {})

    assert res is None
    assert mock_model.generate_content.call_count == 2
    # Retry prompt includes the error
    second_call_prompt = mock_model.generate_content.call_args_list[1][0][0]
    assert "not valid JSON" in second_call_prompt

    # When intent_node receives None, it returns a safe ASK
    state = SessionState(transcript="help me")
    with patch(
        "app.agent.nodes.intent.call_gemini_structured",
        new=AsyncMock(return_value=None),
    ):
        out = await intent_node(state)
    assert out["directive"]["type"] == "ASK"


@pytest.mark.asyncio
async def test_timeout_preserves_state_and_returns_graceful_speak_h3() -> None:
    """Timeout from mocked Gemini -> graceful SPEAK; task state preserved (H3)."""
    state = SessionState(
        session_id="sess_1",
        transcript="WhatsApp-la font size perusa maathanum",
        app="WhatsApp",
        goal="increase font size",
        current_step=2,
    )
    with patch(
        "app.agent.nodes.plan.call_gemini_structured",
        new=AsyncMock(return_value=None),
    ):
        out = await plan_node(state)

    assert out["directive"]["type"] == "SPEAK"
    # Existing task state fields are untouched
    assert state.current_step == 2
    assert state.app == "WhatsApp"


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
