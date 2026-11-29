"""Phase 4 tests: live_agent confidence bands, verify-then-advance, cache invalidation, context."""
from __future__ import annotations

from unittest.mock import patch

import pytest

from app.agent.nodes.live_agent import (
    _LIVE_AGENT_SYSTEM_PREFIX,
    get_live_agent_cache,
    live_agent_node,
)
from app.agent.schemas import Preferences
from app.agent.state import SessionState
from app.db.database import get_session_factory
from app.nav.memory import explore_page_now


def _snap(*, can_scroll_down: bool = False) -> dict:
    return {
        "snapshot_id": "snap_v4_1",
        "package": "com.example.music",
        "screen_signature": "sig_music_home",
        "can_scroll_down": can_scroll_down,
        "elements": [
            {
                "id": "e1",
                "role": "button",
                "text": "Library",
                "desc": "Library tab",
                "view_id": "id/tab_library",
                "region": "bottom_center",
                "clickable": True,
                "scrollable": False,
                "visible": True,
                "clickable_ancestor_id": None,
                "bounds_norm": [0.4, 0.9, 0.6, 0.98],
            },
            {
                "id": "e2",
                "role": "button",
                "text": "Search",
                "desc": "Search songs",
                "view_id": "id/search",
                "region": "top_right",
                "clickable": True,
                "scrollable": False,
                "visible": True,
                "clickable_ancestor_id": None,
                "bounds_norm": [0.8, 0.05, 0.95, 0.12],
            },
        ],
    }


@pytest.fixture(autouse=True)
def _reset_cache() -> None:
    get_live_agent_cache().clear()


@pytest.mark.asyncio
async def test_confidence_bands_and_scroll_vs_ask() -> None:
    # 1. Medium confidence [0.55, 0.80) emits GUIDE_STEP with localized fallback cue
    with patch(
        "app.agent.nodes.live_agent.call_live_agent_model",
        return_value={
            "action": "tap",
            "element_id": "e1",
            "second_candidate_id": "e2",
            "instruction": "Tap Library",
            "confidence": 0.65,
        },
    ):
        med = await live_agent_node(
            SessionState(
                session_id="s_med_ta",
                prefs=Preferences(language="ta"),
                goal="open playlists",
                snapshot=_snap(),
                live_agent_active=True,
            )
        )
    assert med["directive"]["type"] == "GUIDE_STEP"
    assert "தேடல்" in med["directive"]["caption_text"]

    get_live_agent_cache().clear()

    # 2. Low confidence (< 0.55) with can_scroll_down=True emits SCROLL_HINT
    with patch(
        "app.agent.nodes.live_agent.call_live_agent_model",
        return_value={
            "action": "tap",
            "element_id": "e1",
            "instruction": "Maybe tap Library",
            "confidence": 0.35,
        },
    ):
        low_scroll = await live_agent_node(
            SessionState(
                session_id="s_low_scr",
                prefs=Preferences(language="hi"),
                goal="find equalizer",
                snapshot=_snap(can_scroll_down=True),
                live_agent_active=True,
            )
        )
    assert low_scroll["directive"]["type"] == "SCROLL_HINT"
    assert low_scroll["directive"]["direction"] == "down"

    # 3. Low confidence (< 0.55) with can_scroll_down=False emits ASK
    with patch(
        "app.agent.nodes.live_agent.call_live_agent_model",
        return_value={
            "action": "tap",
            "element_id": "e1",
            "instruction": "Maybe tap Library",
            "confidence": 0.35,
        },
    ):
        low_ask = await live_agent_node(
            SessionState(
                session_id="s_low_ask",
                prefs=Preferences(language="en"),
                goal="find equalizer",
                snapshot=_snap(can_scroll_down=False),
                live_agent_active=True,
            )
        )
    assert low_ask["directive"]["type"] == "ASK"


@pytest.mark.asyncio
async def test_verify_then_advance_uses_second_candidate_with_zero_llm_calls() -> None:
    snap = _snap()
    calls = 0

    async def _model(prompt: str, timeout_seconds: float | None = None) -> dict:
        nonlocal calls
        calls += 1
        return {
            "action": "tap",
            "element_id": "e1",
            "second_candidate_id": "e2",
            "instruction": "Tap Library",
            "confidence": 0.85,
        }

    with patch("app.agent.nodes.live_agent.call_live_agent_model", side_effect=_model):
        turn1 = await live_agent_node(
            SessionState(
                session_id="s_vta",
                event_type="UTTERANCE",
                goal="find saved songs",
                snapshot=snap,
                live_agent_active=True,
            )
        )
    assert calls == 1
    assert turn1["directive"]["target_id"] == "e1"
    assert turn1["last_second_candidate_id"] == "e2"

    # Next SCREEN_CHANGED arrives on the SAME screen -> verify-then-advance picks e2 (0 LLM calls)
    with patch("app.agent.nodes.live_agent.call_live_agent_model", side_effect=_model):
        turn2 = await live_agent_node(
            SessionState(
                session_id="s_vta",
                event_type="SCREEN_CHANGED",
                goal="find saved songs",
                snapshot=snap,
                live_agent_active=True,
                steps_done=turn1["steps_done"],
                last_step_history=turn1["last_step_history"],
                last_guided_page_key=turn1["last_guided_page_key"],
                last_second_candidate_id=turn1["last_second_candidate_id"],
                gemini_calls=turn1["gemini_calls"],
            )
        )
    assert calls == 1  # No extra LLM call!
    assert turn2["directive"]["type"] == "GUIDE_STEP"
    assert turn2["directive"]["target_id"] == "e2"
    assert turn2["last_second_candidate_id"] is None


@pytest.mark.asyncio
async def test_stateful_prompt_caps_history_injects_page_knowledge_and_cache_invalidation() -> None:
    snap = _snap()
    async with get_session_factory()() as db:
        await explore_page_now(
            db,
            package="com.example.music",
            elements=snap["elements"],
            screen_signature="sig_music_home",
            use_llm=False,
        )
        await db.commit()

    prompts_seen: list[str] = []

    async def _capture(prompt: str, timeout_seconds: float | None = None) -> dict:
        prompts_seen.append(prompt)
        return {
            "action": "tap",
            "element_id": "e2",
            "instruction": "Tap Search",
            "confidence": 0.9,
        }

    history = [f"tap:e{i}:Step {i}" for i in range(8)]
    with patch("app.agent.nodes.live_agent.call_live_agent_model", side_effect=_capture):
        out = await live_agent_node(
            SessionState(
                session_id="s_hist",
                goal="play classic radio",
                snapshot=snap,
                steps_done=history,
                live_agent_active=True,
            )
        )

    assert "Universal strategy:" in _LIVE_AGENT_SYSTEM_PREFIX
    assert len(prompts_seen) == 1
    assert "Known page:" in prompts_seen[0]
    # Rolling <= 5 steps only (Step 0..2 omitted, Step 3..7 kept)
    assert "Step 0" not in prompts_seen[0]
    assert "Step 7" in prompts_seen[0]
    assert len(out["last_step_history"]) == 5

    # Cache hit on same step_index, then invalidation clears entry
    with patch("app.agent.nodes.live_agent.call_live_agent_model", side_effect=_capture):
        await live_agent_node(
            SessionState(
                session_id="s_hist_2",
                goal="play classic radio",
                snapshot=snap,
                steps_done=history,
                live_agent_active=True,
            )
        )
    assert len(prompts_seen) == 1

    removed = get_live_agent_cache().invalidate_package("com.example.music")
    assert removed >= 1
    with patch("app.agent.nodes.live_agent.call_live_agent_model", side_effect=_capture):
        await live_agent_node(
            SessionState(
                session_id="s_hist_3",
                goal="play classic radio",
                snapshot=snap,
                steps_done=history,
                live_agent_active=True,
            )
        )
    assert len(prompts_seen) == 2
