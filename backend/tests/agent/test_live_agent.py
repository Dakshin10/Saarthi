"""Phase 6 tests for Layer 2 live screen agent, element-id contract, and 50-task eval."""
from __future__ import annotations

import json
from pathlib import Path
from unittest.mock import patch

import pytest

from app.agent.nodes.live_agent import (
    get_live_agent_cache,
    goal_embedding_bucket,
    live_agent_node,
    validate_live_decision,
)
from app.agent.nodes.plan import plan_node
from app.agent.nodes.respond import lint_speech_text
from app.agent.schemas import ScreenSnapshot
from app.agent.state import SessionState


def _snapshot(elements: list[dict] | None = None, pkg: str = "com.google.android.youtube") -> dict:
    return {
        "snapshot_id": "snap-1",
        "package": pkg,
        "screen_signature": "sig-live-1",
        "elements": elements
        if elements is not None
        else [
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
            },
            {
                "id": "e2",
                "role": "text",
                "text": "Captions label",
                "desc": "Captions",
                "view_id": "id/captions_lbl",
                "region": "middle_center",
                "clickable": False,
                "scrollable": False,
                "visible": True,
                "clickable_ancestor_id": "e1",
                "bounds_norm": [0.1, 0.3, 0.8, 0.38],
            },
            {
                "id": "e3",
                "role": "button",
                "text": "Delete account",
                "desc": "Delete account",
                "view_id": "id/delete_acct",
                "region": "bottom_center",
                "clickable": True,
                "scrollable": False,
                "visible": True,
                "clickable_ancestor_id": None,
                "bounds_norm": [0.1, 0.8, 0.9, 0.88],
            },
        ],
    }


@pytest.fixture(autouse=True)
def _clear_live_cache():
    get_live_agent_cache().clear()
    yield
    get_live_agent_cache().clear()


def _live_state(sid: str, goal: str, snap: dict) -> SessionState:
    return SessionState(
        session_id=sid,
        goal=goal,
        snapshot=snap,
        live_agent_active=True,
    )


@pytest.mark.asyncio
async def test_live_agent_happy_paths() -> None:
    snap = _snapshot()
    # 1. tap
    with patch(
        "app.agent.nodes.live_agent.call_live_agent_model",
        return_value={
            "action": "tap",
            "element_id": "e1",
            "instruction": "Tap the Settings button at the top right",
            "expected_change": "Settings menu opens",
            "step_estimate": "Step 1 of 2",
            "confidence": 0.9,
        },
    ):
        out = await live_agent_node(_live_state("s1", "Turn on captions", snap))
    assert out["directive"]["type"] == "GUIDE_STEP"
    assert out["directive"]["target_id"] == "e1"
    assert out["phase"] == "guiding"

    get_live_agent_cache().clear()

    # 2. scroll_down
    with patch(
        "app.agent.nodes.live_agent.call_live_agent_model",
        return_value={
            "action": "scroll_down",
            "element_id": None,
            "instruction": "Scroll down to find Captions",
            "confidence": 0.85,
        },
    ):
        out = await live_agent_node(_live_state("s2", "Turn on captions", snap))
    assert out["directive"]["type"] == "SCROLL_HINT"
    assert out["directive"]["direction"] == "down"

    get_live_agent_cache().clear()

    # 3. user_types
    with patch(
        "app.agent.nodes.live_agent.call_live_agent_model",
        return_value={
            "action": "user_types",
            "element_id": None,
            "instruction": "Type your search word now",
            "confidence": 0.85,
        },
    ):
        out = await live_agent_node(_live_state("s3", "Search video", snap))
    assert out["directive"]["type"] == "SPEAK"

    get_live_agent_cache().clear()

    # 4. done
    with patch(
        "app.agent.nodes.live_agent.call_live_agent_model",
        return_value={
            "action": "done",
            "element_id": None,
            "instruction": "Captions are turned on!",
            "confidence": 0.95,
        },
    ):
        out = await live_agent_node(_live_state("s4", "Turn on captions", snap))
    assert out["directive"]["type"] == "COMPLETE"
    assert out["phase"] == "done"

    get_live_agent_cache().clear()

    # 5. ask_user
    with patch(
        "app.agent.nodes.live_agent.call_live_agent_model",
        return_value={
            "action": "ask_user",
            "element_id": None,
            "instruction": "Which video do you want?",
            "confidence": 0.85,
        },
    ):
        out = await live_agent_node(
            SessionState(session_id="s5", goal="Play video", snapshot=snap, live_agent_active=True)
        )
    assert out["directive"]["type"] == "ASK"


def test_validate_live_decision_rejects_coordinates_and_resolves_ancestor() -> None:
    snap = ScreenSnapshot.model_validate(_snapshot())

    dec, err = validate_live_decision(
        {
            "action": "tap",
            "element_id": "e1",
            "x": 120,
            "y": 340,
            "instruction": "Tap Settings",
            "confidence": 0.9,
        },
        snap,
    )
    assert dec is None
    assert err is not None and "coordinates" in err

    # Non-clickable e2 resolves to clickable_ancestor_id e1
    dec2, err2 = validate_live_decision(
        {
            "action": "tap",
            "element_id": "e2",
            "instruction": "Tap Captions",
            "confidence": 0.9,
        },
        snap,
    )
    assert err2 is None
    assert dec2 is not None and dec2.element_id == "e1"


@pytest.mark.asyncio
async def test_live_agent_retries_once_on_bad_element_and_falls_back_on_second_failure() -> None:
    snap = _snapshot()
    calls: list[str] = []

    async def _bad_then_good(prompt: str, timeout_seconds: float | None = None):
        calls.append(prompt)
        if len(calls) == 1:
            return {
                "action": "tap",
                "element_id": "e999",
                "instruction": "Tap missing button",
                "confidence": 0.9,
            }
        return {
            "action": "tap",
            "element_id": "e1",
            "instruction": "Tap Settings",
            "confidence": 0.9,
        }

    with patch("app.agent.nodes.live_agent.call_live_agent_model", side_effect=_bad_then_good):
        out = await live_agent_node(_live_state("s-retry", "Open settings", snap))
    assert len(calls) == 2
    assert "PREVIOUS ATTEMPT ERROR" in calls[1]
    assert out["directive"]["type"] == "GUIDE_STEP"
    assert out["directive"]["target_id"] == "e1"

    get_live_agent_cache().clear()

    # Second failure -> ASK fallback
    async def _always_bad(prompt: str, timeout_seconds: float | None = None):
        return {
            "action": "tap",
            "element_id": "missing",
            "instruction": "Tap it",
            "confidence": 0.9,
        }

    with patch("app.agent.nodes.live_agent.call_live_agent_model", side_effect=_always_bad):
        out2 = await live_agent_node(_live_state("s-fail2", "Open settings", snap))
    assert out2["directive"]["type"] == "ASK"

    get_live_agent_cache().clear()

    # Low confidence -> ASK fallback
    async def _low_conf(prompt: str, timeout_seconds: float | None = None):
        return {
            "action": "tap",
            "element_id": "e1",
            "instruction": "Maybe tap Settings",
            "confidence": 0.2,
        }

    with patch("app.agent.nodes.live_agent.call_live_agent_model", side_effect=_low_conf):
        out3 = await live_agent_node(_live_state("s-low", "Open settings", snap))
    assert out3["directive"]["type"] == "ASK"


@pytest.mark.asyncio
async def test_live_agent_veto_and_cache_and_speech_lint() -> None:
    snap = _snapshot()

    # High-risk label triggers Phase 4 veto -> HOLD
    with patch(
        "app.agent.nodes.live_agent.call_live_agent_model",
        return_value={
            "action": "tap",
            "element_id": "e3",
            "instruction": "Tap Delete account",
            "confidence": 0.95,
        },
    ):
        out = await live_agent_node(_live_state("s-veto", "Remove my account", snap))
    assert out["directive"]["type"] == "HOLD"

    get_live_agent_cache().clear()

    # Cache hit skips model call on second identical (pkg, app_version, fingerprint, goal_bucket)
    call_count = 0

    async def _count_model(prompt: str, timeout_seconds: float | None = None):
        nonlocal call_count
        call_count += 1
        return {
            "action": "tap",
            "element_id": "e1",
            "instruction": "Tap Settings",
            "confidence": 0.92,
        }

    with patch("app.agent.nodes.live_agent.call_live_agent_model", side_effect=_count_model):
        await live_agent_node(_live_state("s-c1", "Turn on captions", snap))
        out_cached = await live_agent_node(_live_state("s-c2", "Turn on captions", snap))
    assert call_count == 1
    assert out_cached["directive"]["target_id"] == "e1"
    assert goal_embedding_bucket("Turn on captions") == goal_embedding_bucket("captions on turn")

    # lint_speech_text enforces <= 15 words
    long_text = " ".join(["tap"] * 25)
    assert len(lint_speech_text(long_text).split()) <= 15


@pytest.mark.asyncio
async def test_plan_node_falls_back_to_live_agent_when_kb_miss() -> None:
    snap = _snapshot()

    async def _no_nav(*args, **kwargs):
        return None

    with (
        patch("app.agent.nodes.plan.plan_from_nav_kb", side_effect=_no_nav),
        patch("app.agent.nodes.plan.find_recipe", return_value=None),
    ):
        out = await plan_node(
            SessionState(
                session_id="s-plan",
                goal="Unknown app task",
                intent="unknown_intent",
                snapshot=snap,
            )
        )
    assert out["live_agent_active"] is True
    assert out["plan"] is None


@pytest.mark.asyncio
async def test_eval_50_recorded_tasks_harness() -> None:
    import sys

    repo_root = str(Path(__file__).resolve().parents[3])
    if repo_root not in sys.path:
        sys.path.insert(0, repo_root)

    from eval.live_agent.runner import FIXTURES_PATH, evaluate_tasks

    data = json.loads(Path(FIXTURES_PATH).read_text(encoding="utf-8"))
    assert len(data["tasks"]) == 50
    report = await evaluate_tasks(data["tasks"])
    assert report["tasks_total"] == 50
    assert report["task_success"] == 1.0
    assert report["step_accuracy"] == 1.0
