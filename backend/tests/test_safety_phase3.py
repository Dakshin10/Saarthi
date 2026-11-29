from __future__ import annotations

import pytest

from app.agent.nodes.safety import safety_node
from app.agent.state import SessionState
from app.safety.policy import blocks_irreversible_jump, compute_risk_tier, veto_step_reason


def test_word_boundary_prevents_false_positive_veto_on_display_or_recall() -> None:
    assert veto_step_reason(labels=["Display size"], caption_text="Tap Display") is None
    assert veto_step_reason(labels=["Recall Settings"], caption_text="Tap Recall Settings") is None
    assert (
        veto_step_reason(labels=["Pay Now"], caption_text="Tap Pay Now")
        == "vetoed_high_risk_control"
    )
    assert compute_risk_tier("Display", None, "com.whatsapp", "none") == "none"
    assert compute_risk_tier("Pay", None, "com.whatsapp", "none") == "high"


def test_blocks_irreversible_jump_when_prior_input_blank() -> None:
    steps = [
        {"target_spec": {"roles": ["edit_text"], "view_id_hints": ["amount_box"]}, "risk": "none"},
        {"target_spec": {"roles": ["button"], "view_id_hints": ["pay_btn"]}, "risk": "high"},
    ]
    assert blocks_irreversible_jump(steps, 1, {"amount_box": ""}) is True
    assert blocks_irreversible_jump(steps, 1, {"amount_box": "250"}) is False


@pytest.mark.asyncio
async def test_safety_node_blocks_irreversible_jump_live() -> None:
    state = SessionState(
        session_id="s_jump",
        install_id="i_jump",
        transcript="tap submit",
        current_step=1,
        snapshot={
            "package": "com.example.bill",
            "elements": [
                {"id": "e0", "view_id": "amount_box", "text": "", "desc": None},
                {"id": "e1", "view_id": "submit_btn", "text": "Continue", "desc": None},
            ],
        },
        plan={
            "steps": [
                {
                    "target_spec": {"roles": ["edit_text"], "view_id_hints": ["amount_box"]},
                    "risk": "none",
                },
                {
                    "target_spec": {"roles": ["button"], "view_id_hints": ["submit_btn"]},
                    "risk": "high",
                },
            ]
        },
        directive={"type": "GUIDE_STEP", "target_id": "e1"},
    )
    out = await safety_node(state)
    assert out["directive"]["type"] == "HOLD"
    assert out["directive"]["reason"] == "irreversible_jump_blocked"

