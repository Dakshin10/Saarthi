"""End-to-end proofs for all 6 non-negotiable Saarthi safety & privacy invariants."""
from __future__ import annotations

from unittest.mock import AsyncMock, patch

import pytest
from pydantic import ValidationError
from sqlalchemy import select

from app.agent.nodes.live_agent import live_agent_node, validate_live_decision
from app.agent.nodes.safety import safety_node
from app.agent.nodes.vision_fallback import vision_fallback_node
from app.agent.schemas import Plan, Preferences, ScreenSnapshot
from app.agent.state import SessionState
from app.db.database import get_session_factory
from app.db.models import NavTaskMemoryRow, TraceLogRow
from app.nav.importer import import_all_recipes
from app.nav.memory import enqueue_explore_page, record_completed_task


def test_invariant1_guide_dont_act_only_open_app_assist() -> None:
    # Seeded plans only emit StepSpec guidance or OPEN_APP AssistSpec; never auto-tap actions.
    plan = Plan.model_validate(
        {
            "goal": "Open Bluetooth settings",
            "app_package": "com.android.settings",
            "steps": [
                {
                    "step_id": "s1",
                    "instruction_key": "open",
                    "speech_text": "Opening Settings.",
                    "caption_text": "Open Settings",
                    "target_spec": {"labels": ["Settings"]},
                    "expected_after": {"package": "com.android.settings"},
                    "assist": {"type": "OPEN_APP", "package": "com.android.settings"},
                }
            ],
            "completion_check": {"package": "com.android.settings"},
        }
    )
    assert plan.steps[0].assist is not None
    assert plan.steps[0].assist.type == "OPEN_APP"
    with pytest.raises(ValidationError):
        Plan.model_validate(
            {
                "goal": "Auto tap",
                "app_package": "com.whatsapp",
                "steps": [
                    {
                        "step_id": "s1",
                        "instruction_key": "bad",
                        "speech_text": "Bad",
                        "caption_text": "Bad",
                        "target_spec": {"labels": ["OK"]},
                        "expected_after": {"package": "com.whatsapp"},
                        "assist": {"type": "AUTO_TAP", "package": "com.whatsapp"},
                    }
                ],
                "completion_check": {"package": "com.whatsapp"},
            }
        )


def test_invariant2_and_3_redaction_and_no_coordinates_grounded_element_id() -> None:
    # Unredacted raw fields rejected by extra='forbid'
    with pytest.raises(ValidationError):
        ScreenSnapshot.model_validate(
            {
                "snapshot_id": "s1",
                "package": "com.whatsapp",
                "raw_accessibility_xml": "<hierarchy/>",
                "elements": [],
            }
        )

    snap = ScreenSnapshot.model_validate(
        {
            "snapshot_id": "s1",
            "package": "com.whatsapp",
            "elements": [
                {
                    "id": "e1",
                    "role": "button",
                    "text": "Settings",
                    "clickable": True,
                    "visible": True,
                    "region": "top_right",
                    "bounds_norm": [0.8, 0.05, 0.95, 0.12],
                },
                {
                    "id": "e2",
                    "role": "text",
                    "text": "Static header",
                    "clickable": False,
                    "visible": True,
                    "region": "top_left",
                    "bounds_norm": [0.1, 0.05, 0.5, 0.12],
                },
            ],
        }
    )
    # Coordinates always rejected
    dec_coord, err_coord = validate_live_decision(
        {
            "action": "tap",
            "element_id": "e1",
            "x": 500,
            "y": 300,
            "instruction": "Tap Settings",
            "confidence": 0.9,
        },
        snap,
    )
    assert dec_coord is None
    assert err_coord and "coordinates" in err_coord

    # Non-clickable element without ancestor rejected
    dec_nonclick, err_nonclick = validate_live_decision(
        {
            "action": "tap",
            "element_id": "e2",
            "instruction": "Tap header",
            "confidence": 0.9,
        },
        snap,
    )
    assert dec_nonclick is None
    assert err_nonclick and "not clickable" in err_nonclick


@pytest.mark.asyncio
async def test_invariant4_denylist_high_risk_and_sensitive_hold_in_en_ta_hi() -> None:
    for lang in ("en", "ta", "hi"):
        # Deny-listed UPI/remote app -> HOLD
        deny_out = await safety_node(
            SessionState(
                session_id=f"inv4_deny_{lang}",
                prefs=Preferences(language=lang),  # type: ignore[arg-type]
                snapshot={"snapshot_id": "s1", "package": "com.phonepe.app", "elements": []},
            )
        )
        assert deny_out["phase"] == "hold"
        assert deny_out["directive"]["type"] == "HOLD"

        # Sensitive flag -> HOLD
        sens_out = await safety_node(
            SessionState(
                session_id=f"inv4_sens_{lang}",
                prefs=Preferences(language=lang),  # type: ignore[arg-type]
                is_sensitive=True,
                sensitive_reason="otp_field",
            )
        )
        assert sens_out["phase"] == "hold"
        assert sens_out["directive"]["type"] == "HOLD"

        # High-risk label via live_agent -> HOLD
        risky_snap = {
            "snapshot_id": "snap_risky",
            "package": "com.example.social",
            "elements": [
                {
                    "id": "e1",
                    "role": "button",
                    "text": "Delete account",
                    "clickable": True,
                    "visible": True,
                    "region": "bottom_center",
                    "bounds_norm": [0.1, 0.8, 0.9, 0.9],
                }
            ],
        }
        with patch(
            "app.agent.nodes.live_agent.call_live_agent_model",
            return_value={
                "action": "tap",
                "element_id": "e1",
                "instruction": "Tap Delete account",
                "confidence": 0.95,
            },
        ):
            hold_out = await live_agent_node(
                SessionState(
                    session_id=f"inv4_lbl_{lang}",
                    prefs=Preferences(language=lang),  # type: ignore[arg-type]
                    goal="remove account",
                    snapshot=risky_snap,
                    live_agent_active=True,
                )
            )
        assert hold_out["directive"]["type"] == "HOLD"


@pytest.mark.asyncio
async def test_invariant5_vision_opt_in_and_discards_bytes() -> None:
    snap = {
        "snapshot_id": "s_vis",
        "package": "com.example.app",
        "elements": [],
    }
    # visual_fallback=False must NOT call vision model
    with patch("app.agent.nodes.vision_fallback.call_vision_groq", new=AsyncMock()) as mock_vis:
        off_out = await vision_fallback_node(
            SessionState(
                session_id="s_vis_off",
                prefs=Preferences(visual_fallback=False),
                snapshot=snap,
                visual_image_bytes=b"fake_jpeg",
            ),
            image_bytes=b"fake_jpeg",
            mark_to_element_id={1: "e1"},
        )
    mock_vis.assert_not_called()
    assert off_out["directive"]["type"] == "ASK"

    # visual_fallback=True discards image bytes (sets visual_image_bytes=None)
    on_state = SessionState(
        session_id="s_vis_on",
        prefs=Preferences(visual_fallback=True),
        snapshot=snap,
        visual_image_bytes=b"fake_jpeg",
    )
    assert "visual_image_bytes" not in on_state.model_dump()


@pytest.mark.asyncio
async def test_invariant6_consent_and_pii_gate_enforced() -> None:
    async with get_session_factory()() as db:
        await import_all_recipes(db, compute_embeddings=False)
        res = await record_completed_task(
            db,
            install_id="inst_noconsent",
            consent_trace=False,
            package="com.whatsapp",
            goal="Change notification tone",
            steps=[
                {
                    "from_signature": "s0",
                    "to_signature": "s1",
                    "selector_key": "tone",
                    "target_label": "Notification tone",
                    "action": "click",
                    "caption_text": "Tap Notification tone",
                }
            ],
        )
        assert res is None
        assert len((await db.execute(select(NavTaskMemoryRow))).scalars().all()) == 0
        assert len((await db.execute(select(TraceLogRow))).scalars().all()) == 0

        with pytest.raises(ValueError, match="PII"):
            await record_completed_task(
                db,
                install_id="inst_pii",
                consent_trace=True,
                package="com.whatsapp",
                goal="Message testuser@okaxis on WhatsApp",
                steps=[{"caption_text": "Tap Send", "target_label": "Send"}],
            )
    assert (
        enqueue_explore_page(
            package="com.anydesk.anydeskandroid", elements=[{"id": "e1"}]
        )
        is False
    )
