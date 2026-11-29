from __future__ import annotations

from unittest.mock import AsyncMock, patch

import pytest

from app.agent.nodes.intent import answer_node, intent_node
from app.agent.nodes.plan import _resolve_installed_package
from app.agent.schemas import Event, UtterancePayload
from app.agent.state import SessionState
from app.api.v1.sessions import _canned_response


def test_canned_response_is_not_hardcoded_whatsapp_font() -> None:
    resp = _canned_response(
        Event(
            event_seq=1,
            type="UTTERANCE",
            utterance=UtterancePayload(text="Turn on Bluetooth"),
        )
    )
    assert resp.plan is None
    assert "WhatsApp" not in resp.directive.caption_text
    assert "ezhuthu" not in resp.directive.speech_text


def test_resolve_installed_package_uses_device_apps_and_system_settings() -> None:
    device_apps = [
        {"label": "Swiggy", "package_name": "in.swiggy.android"},
        {"label": "Instagram", "package_name": "com.instagram.android"},
    ]
    assert (
        _resolve_installed_package("Swiggy", "Order food on Swiggy", device_apps)
        == "in.swiggy.android"
    )
    assert (
        _resolve_installed_package(None, "mute someone on Instagram", device_apps)
        == "com.instagram.android"
    )
    assert (
        _resolve_installed_package(None, "Turn on Bluetooth please", device_apps)
        == "com.android.settings"
    )


@pytest.mark.asyncio
async def test_intent_routes_system_settings_and_answer_node_returns_dynamic_reply() -> None:
    state = SessionState(
        transcript="Turn on Bluetooth",
        device_apps=[{"label": "Instagram", "package_name": "com.instagram.android"}],
    )
    with patch(
        "app.agent.nodes.intent.call_gemini_structured",
        new=AsyncMock(return_value=None),
    ):
        out = await intent_node(state)
    assert out["intent_class"] == "task"
    assert out["app"] == "Settings"
    assert "directive" not in out

    answered = await answer_node(
        SessionState(
            intent_class="how_to_question",
            answer_speech="Tap the Wi-Fi tile in Quick Settings.",
            answer_caption="Tap the Wi-Fi tile in Quick Settings.",
        )
    )
    assert answered["directive"]["caption_text"] == "Tap the Wi-Fi tile in Quick Settings."
