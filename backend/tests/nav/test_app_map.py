"""App-map planner: deterministic routing over a crawled map; LLM only picks the destination."""
from __future__ import annotations

from typing import Any
from unittest.mock import AsyncMock, patch

import pytest

from app.nav import app_map as am

_MAP: dict[str, Any] = {
    "package": "com.example.chat",
    "app_label": "ExampleChat",
    "pages": {
        "home": {"title": "Home", "path": [], "controls": [
            {"label": "More options", "region": "top_right"},
            {"label": "Calls, ongoing call", "region": "bottom_right"},
        ]},
        "p1": {"title": "More options", "path": ["More options"], "controls": [
            {"label": "Settings", "region": "top_right"},
        ]},
        "p2": {"title": "Settings", "path": ["More options", "Settings"], "controls": [
            {"label": "Chats", "region": "middle_center"},
        ]},
        "p3": {"title": "Chats", "path": ["More options", "Settings", "Chats"], "controls": [
            {"label": "Enter is send", "region": "middle_center", "toggle": True},
        ]},
        "chat": {"title": "Chat", "path": ["<list item>"], "controls": [
            {"label": "Voice call", "region": "top_right"},
        ]},
    },
    "edges": [
        {"from": "home", "label": "More options", "to": "p1"},
        {"from": "p1", "label": "Settings", "to": "p2"},
        {"from": "p2", "label": "Chats", "to": "p3"},
        {"from": "home", "label": "", "to": "chat", "runtime": "list_item"},
    ],
}


def _pick(cid: str, conf: float = 0.9) -> AsyncMock:
    client = AsyncMock()
    client.structured = AsyncMock(return_value={"target_id": cid, "confidence": conf})
    return client


@pytest.fixture(autouse=True)
def _fake_map(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(am, "load_app_map", lambda pkg: _MAP if pkg == _MAP["package"] else None)


def _cid(page: str, label: str) -> str:
    idx = [c["label"] for c in _MAP["pages"][page]["controls"]].index(label)
    return f"{page}#{idx}"


@pytest.mark.asyncio
async def test_routes_toggle_through_menus_with_real_labels() -> None:
    with patch.object(am, "get_llm_client", return_value=_pick(_cid("p3", "Enter is send"))):
        res = await am.plan_from_app_map(package="com.example.chat", goal="enable enter is send",
                                         current_package="com.example.chat")
    assert res is not None
    plan, _ = res
    assert [s.caption_text for s in plan.steps] == [
        "Tap More options", "Tap Settings", "Tap Chats", "Turn on Enter is send",
    ]


@pytest.mark.asyncio
async def test_call_routes_via_pick_a_person_row_and_opens_app_first() -> None:
    with patch.object(am, "get_llm_client", return_value=_pick(_cid("chat", "Voice call"))):
        res = await am.plan_from_app_map(package="com.example.chat", goal="call my son",
                                         current_package="ai.saarthi")
    assert res is not None
    steps = res[0].steps
    assert steps[0].assist is not None and steps[0].assist.type == "OPEN_APP"
    assert steps[1].target_spec.labels == [] and steps[1].target_spec.roles == ["list_item"]
    assert steps[2].caption_text == "Tap Voice call"


@pytest.mark.asyncio
async def test_bottom_tab_label_head_is_matchable() -> None:
    with patch.object(am, "get_llm_client", return_value=_pick(_cid("home", "Calls, ongoing call"))):
        res = await am.plan_from_app_map(package="com.example.chat", goal="open calls",
                                         current_package="com.example.chat")
    assert res is not None
    assert res[0].steps[-1].target_spec.labels == ["Calls, ongoing call", "Calls"]


@pytest.mark.asyncio
async def test_none_or_low_confidence_falls_through() -> None:
    with patch.object(am, "get_llm_client", return_value=_pick("none")):
        assert await am.plan_from_app_map(package="com.example.chat", goal="x") is None
    with patch.object(am, "get_llm_client", return_value=_pick(_cid("p2", "Chats"), 0.2)):
        assert await am.plan_from_app_map(package="com.example.chat", goal="x") is None


@pytest.mark.asyncio
async def test_unknown_package_has_no_map() -> None:
    assert await am.plan_from_app_map(package="com.unknown", goal="anything") is None
