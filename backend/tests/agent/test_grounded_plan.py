"""Phase 7 tests: Google-Search-grounded high-level plan & screen-override behavior."""
from __future__ import annotations

from unittest.mock import patch

import pytest

from app.agent.nodes.grounded_plan import parse_grounded_steps
from app.agent.nodes.live_agent import get_live_agent_cache, live_agent_node
from app.agent.nodes.plan import _app_to_package, plan_node
from app.agent.schemas import EventResponse
from app.agent.state import SessionState


def test_parse_grounded_steps_clamps_and_cleans() -> None:
    raw = (
        "Here are the steps:\n"
        "1. Open YouTube app\n"
        "2. Tap your profile picture\n"
        "3. Tap Settings\n"
        "4. Tap Captions\n"
        "5. Turn on captions\n"
        "6. Choose English\n"
        "7. Go back to video\n"
        "8. Extra step beyond seven\n"
    )
    steps = parse_grounded_steps(raw)
    assert len(steps) == 7
    assert steps[0] == "Open YouTube app"
    assert steps[-1] == "Go back to video"


@pytest.mark.asyncio
async def test_plan_node_fetches_grounded_plan_and_hides_urls_from_user() -> None:
    sample_steps = [
        "Open Chrome",
        "Tap three dots menu",
        "Tap Settings",
        "Tap Accessibility",
        "Drag text scaling slider",
    ]
    sample_urls = ["https://support.google.com/chrome/answer/123"]

    with (
        patch("app.agent.nodes.plan.plan_from_nav_kb", return_value=None),
        patch("app.agent.nodes.plan.find_recipe", return_value=None),
        patch(
            "app.agent.nodes.plan.fetch_grounded_high_level_plan",
            return_value=(sample_steps, sample_urls),
        ),
    ):
        out = await plan_node(
            SessionState(
                session_id="s-g1",
                goal="Make text bigger in Chrome",
                app="Chrome",
                intent="unknown_intent",
            )
        )

    assert out["phase"] == "confirming"
    assert out["live_agent_active"] is True
    assert out["high_level_plan"] == sample_steps
    assert out["grounding_source_urls"] == sample_urls
    assert out["directive"]["type"] == "CONFIRM_INTENT"
    assert "http" not in out["directive"]["speech_text"]
    assert "http" not in out["directive"]["caption_text"]

    # EventResponse exposes high_level_plan but never grounding_source_urls
    resp = EventResponse(
        event_seq=1,
        directive=out["directive"],
        plan=None,
        high_level_plan=out["high_level_plan"],
    )
    dumped = resp.model_dump()
    assert dumped["high_level_plan"] == sample_steps
    assert "grounding_source_urls" not in dumped


@pytest.mark.asyncio
async def test_live_agent_overrides_conflicting_grounded_hint() -> None:
    get_live_agent_cache().clear()
    snap = {
        "snapshot_id": "snap-conflict",
        "package": "com.android.chrome",
        "screen_signature": "sig-chrome-1",
        "elements": [
            {
                "id": "e1",
                "role": "button",
                "text": "Display and accessibility",
                "desc": "Display and accessibility",
                "view_id": "id/display_a11y",
                "region": "middle_center",
                "clickable": True,
                "scrollable": False,
                "visible": True,
                "clickable_ancestor_id": None,
                "bounds_norm": [0.1, 0.3, 0.9, 0.4],
            }
        ],
    }
    captured_prompts: list[str] = []

    async def _mock_model(prompt: str, timeout_seconds: float | None = None):
        captured_prompts.append(prompt)
        # Hint said "Tap Accessibility", but live screen has "Display and accessibility" (e1)
        return {
            "action": "tap",
            "element_id": "e1",
            "instruction": "Tap Display and accessibility",
            "confidence": 0.91,
        }

    with patch("app.agent.nodes.live_agent.call_live_agent_model", side_effect=_mock_model):
        out = await live_agent_node(
            SessionState(
                session_id="s-conflict",
                goal="Make text bigger in Chrome",
                snapshot=snap,
                live_agent_active=True,
                high_level_plan=["Open Chrome", "Tap Settings", "Tap Accessibility"],
            )
        )

    assert len(captured_prompts) == 1
    assert "ALWAYS overrides conflicting hints" in captured_prompts[0]
    assert "Tap Accessibility" in captured_prompts[0]
    assert out["directive"]["type"] == "GUIDE_STEP"
    assert out["directive"]["target_id"] == "e1"


def test_app_to_package_and_event_response_package_propagation() -> None:
    assert _app_to_package("YouTube") == "com.google.android.youtube"
    assert _app_to_package("Chrome") == "com.android.chrome"
    assert _app_to_package("Gmail") == "com.google.android.gm"
    assert _app_to_package("Google Maps") == "com.google.android.apps.maps"
    assert _app_to_package("Clock") == "com.google.android.deskclock"
    assert _app_to_package("Play Store") == "com.android.vending"
    assert _app_to_package("WhatsApp") == "com.whatsapp"
    assert _app_to_package("Settings") == "com.android.settings"

    resp = EventResponse(
        event_seq=1,
        directive={
            "type": "CONFIRM_INTENT",
            "speech_text": "Opening YouTube",
            "caption_text": "Opening YouTube",
            "chips": ["Start", "Cancel"],
        },
        plan=None,
        high_level_plan=["Open YouTube", "Tap Captions"],
        app_package=_app_to_package("YouTube"),
    )
    dumped = resp.model_dump()
    assert dumped["app_package"] == "com.google.android.youtube"

