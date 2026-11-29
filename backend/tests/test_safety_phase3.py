from __future__ import annotations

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
