"""Phase 8 tests: OEM/SDK prompt & cache keying, ask_user options, scroll, and user_types."""
from __future__ import annotations

from unittest.mock import patch

import pytest

from app.agent.nodes.live_agent import get_live_agent_cache, live_agent_node
from app.agent.state import SessionState


def _snap() -> dict:
    return {
        "snapshot_id": "snap-p8",
        "package": "com.google.android.youtube",
        "screen_signature": "sig-p8",
        "elements": [
            {
                "id": "e1",
                "role": "button",
                "text": "Settings",
                "desc": "Settings",
                "view_id": "id/settings",
                "region": "top_right",
                "clickable": True,
                "scrollable": False,
                "visible": True,
                "clickable_ancestor_id": None,
                "bounds_norm": [0.8, 0.05, 0.95, 0.12],
            }
        ],
    }


@pytest.fixture(autouse=True)
def _clear_cache():
    get_live_agent_cache().clear()
    yield
    get_live_agent_cache().clear()


@pytest.mark.asyncio
async def test_oem_and_android_sdk_included_in_prompt_and_cache_key() -> None:
    snap = _snap()
    prompts: list[str] = []

    async def _fake_model(prompt: str, timeout_seconds: float | None = None):
        prompts.append(prompt)
        return {
            "action": "tap",
            "element_id": "e1",
            "instruction": "Tap Settings",
            "confidence": 0.9,
        }

    with patch("app.agent.nodes.live_agent.call_live_agent_model", side_effect=_fake_model):
        await live_agent_node(
            SessionState(
                session_id="s-oem-1",
                goal="Open settings",
                snapshot=snap,
                live_agent_active=True,
                oem="xiaomi",
                android_sdk=34,
            )
        )
        # Same OEM & SDK -> cache hit (no new model call)
        await live_agent_node(
            SessionState(
                session_id="s-oem-2",
                goal="Open settings",
                snapshot=snap,
                live_agent_active=True,
                oem="xiaomi",
                android_sdk=34,
            )
        )
        # Different OEM -> cache miss (new model call)
        await live_agent_node(
            SessionState(
                session_id="s-oem-3",
                goal="Open settings",
                snapshot=snap,
                live_agent_active=True,
                oem="samsung",
                android_sdk=34,
            )
        )

    assert len(prompts) == 2
    assert "Device OEM: xiaomi, Android SDK: 34" in prompts[0]
    assert "Device OEM: samsung, Android SDK: 34" in prompts[1]


@pytest.mark.asyncio
async def test_ask_user_options_and_scroll_and_user_types() -> None:
    snap = _snap()

    # ask_user with 2-3 option buttons
    with patch(
        "app.agent.nodes.live_agent.call_live_agent_model",
        return_value={
            "action": "ask_user",
            "element_id": None,
            "instruction": "Which account do you want to use?",
            "confidence": 0.85,
            "options": ["Personal", "Work", "Stop"],
        },
    ):
        out = await live_agent_node(
            SessionState(
                session_id="s-ask-opts",
                goal="Switch account",
                snapshot=snap,
                live_agent_active=True,
            )
        )
    assert out["directive"]["type"] == "ASK"
    assert out["directive"]["chips"] == ["Personal", "Work", "Stop"]

    get_live_agent_cache().clear()

    # scroll_up banner
    with patch(
        "app.agent.nodes.live_agent.call_live_agent_model",
        return_value={
            "action": "scroll_up",
            "element_id": None,
            "instruction": "Swipe up to see all apps",
            "confidence": 0.9,
        },
    ):
        out_scroll = await live_agent_node(
            SessionState(
                session_id="s-scroll-up",
                goal="Open YouTube",
                snapshot=snap,
                live_agent_active=True,
            )
        )
    assert out_scroll["directive"]["type"] == "SCROLL_HINT"
    assert out_scroll["directive"]["direction"] == "up"

    get_live_agent_cache().clear()

    # user_types waiting
    with patch(
        "app.agent.nodes.live_agent.call_live_agent_model",
        return_value={
            "action": "user_types",
            "element_id": None,
            "instruction": "Type the name you want to search",
            "confidence": 0.9,
        },
    ):
        out_type = await live_agent_node(
            SessionState(
                session_id="s-type",
                goal="Search in YouTube",
                snapshot=snap,
                live_agent_active=True,
            )
        )
    assert out_type["directive"]["type"] == "SPEAK"
    assert "Type" in out_type["directive"]["caption_text"]
