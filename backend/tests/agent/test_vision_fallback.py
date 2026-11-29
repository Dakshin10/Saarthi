"""Phase 11 tests: Layer 3 vision fallback, sparseness, opt-in gate, and mark mapping."""
from __future__ import annotations

from unittest.mock import patch

import pytest

from app.agent.nodes.vision_fallback import is_tree_sparse, vision_fallback_node
from app.agent.schemas import Preferences, ScreenSnapshot
from app.agent.state import SessionState


def _sparse_snap() -> dict:
    return {
        "snapshot_id": "snap-sparse",
        "package": "com.example.game",
        "screen_signature": "sig-sparse",
        "elements": [
            {
                "id": "e1",
                "role": "button",
                "text": None,
                "desc": None,
                "view_id": "id/btn_1",
                "region": "middle_center",
                "clickable": True,
                "scrollable": False,
                "visible": True,
                "bounds_norm": [0.2, 0.3, 0.5, 0.4],
            },
            {
                "id": "e2",
                "role": "button",
                "text": "Play",
                "desc": "Play",
                "view_id": "id/play",
                "region": "bottom_center",
                "clickable": True,
                "scrollable": False,
                "visible": True,
                "bounds_norm": [0.3, 0.7, 0.7, 0.8],
            },
        ],
    }


def test_is_tree_sparse() -> None:
    sparse = ScreenSnapshot.model_validate(_sparse_snap())
    assert is_tree_sparse(sparse, min_labeled_clickables=3) is True

    rich_dict = _sparse_snap()
    rich_dict["elements"] = [
        {
            "id": f"e{i}",
            "role": "button",
            "text": f"Btn {i}",
            "desc": f"Btn {i}",
            "view_id": f"id/b{i}",
            "region": "middle_center",
            "clickable": True,
            "scrollable": False,
            "visible": True,
            "bounds_norm": [0.1, 0.1 * i, 0.9, 0.1 * i + 0.08],
        }
        for i in range(1, 5)
    ]
    rich = ScreenSnapshot.model_validate(rich_dict)
    assert is_tree_sparse(rich, min_labeled_clickables=3) is False


@pytest.mark.asyncio
async def test_vision_fallback_requires_opt_in_and_maps_numbered_marks() -> None:
    snap = _sparse_snap()

    # 1. Default visual_fallback=False blocks vision call
    with patch("app.agent.nodes.vision_fallback.call_vision_gemini") as mock_call:
        out_off = await vision_fallback_node(
            SessionState(
                session_id="s-v1",
                goal="Tap Play",
                snapshot=snap,
                prefs=Preferences(visual_fallback=False),
            ),
            image_bytes=b"fakejpeg",
        )
    mock_call.assert_not_called()
    assert out_off["directive"]["type"] == "ASK"

    # 2. Opt-in visual_fallback=True maps mark_number -> element_id and discards bytes
    with patch(
        "app.agent.nodes.vision_fallback.call_vision_gemini",
        return_value={
            "action": "tap",
            "mark_number": 2,
            "instruction": "Tap Play",
            "confidence": 0.91,
        },
    ):
        out_on = await vision_fallback_node(
            SessionState(
                session_id="s-v2",
                goal="Tap Play",
                snapshot=snap,
                prefs=Preferences(visual_fallback=True),
            ),
            image_bytes=b"fakejpeg",
            mark_to_element_id={1: "e1", 2: "e2"},
        )
    assert out_on["directive"]["type"] == "GUIDE_STEP"
    assert out_on["directive"]["target_id"] == "e2"
    assert "image_bytes" not in out_on
