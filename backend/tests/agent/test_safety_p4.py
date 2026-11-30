"""Phase 4 tests: server safety veto list and /v1/safety/config endpoint."""
from __future__ import annotations

import pytest
from httpx import ASGITransport, AsyncClient

from app.agent.nodes.safety import safety_node
from app.agent.schemas import GuideStepDirective
from app.agent.state import SessionState
from app.main import app
from app.safety.policy import veto_step_reason


@pytest.mark.parametrize(
    ("label", "instruction_key", "package"),
    [
        ("Pay ₹500", "tap_pay", "com.whatsapp"),
        ("Delete account", "delete_account", "com.whatsapp"),
        ("Sign out", "sign_out_btn", "com.android.settings"),
        ("Log out", "logout", "com.whatsapp"),
        ("Factory reset", "factory_reset", "com.android.settings"),
        ("Erase all data", "reset_device", "com.android.settings"),
        ("Send money", "transfer", "com.phonepe.app"),
    ],
)
@pytest.mark.asyncio
async def test_safety_node_vetoes_restricted_plan_steps(
    label: str, instruction_key: str, package: str
) -> None:
    assert veto_step_reason(
        labels=[label],
        caption_text=f"Tap {label}",
        instruction_key=instruction_key,
        package=package,
    ) is not None

    state = SessionState(
        session_id="sess_veto",
        install_id="inst_veto",
        current_step=0,
        snapshot={
            "snapshot_id": "snap_1",
            "package": package,
            "sensitive": False,
            "elements": [
                {
                    "id": "e0",
                    "role": "button",
                    "text": label,
                    "desc": None,
                    "view_id": None,
                    "clickable": True,
                    "visible": True,
                    "region": "bottom_center",
                    "bounds_norm": [0.1, 0.8, 0.9, 0.9],
                }
            ],
        },
        plan={
            "plan_version": 1,
            "goal": "Restricted test",
            "app_package": package,
            "steps": [
                {
                    "step_id": "s1",
                    "instruction_key": instruction_key,
                    "speech_text": f"Tap {label}",
                    "caption_text": f"Tap {label}",
                    "target_spec": {"labels": [label]},
                    "expected_after": {"package": package},
                    "risk": "none",
                }
            ],
            "completion_check": {"package": package},
        },
        directive=GuideStepDirective(
            snapshot_id="snap_1",
            step_id="s1",
            step_index=1,
            step_total=1,
            target_id="e0",
            speech_text=f"Tap {label}",
            caption_text=f"Tap {label}",
            plan_version=1,
        ).model_dump(),
    )

    out = await safety_node(state)
    assert out["directive"]["type"] == "HOLD"


@pytest.mark.asyncio
async def test_safety_config_endpoint_returns_denylists() -> None:
    async with AsyncClient(transport=ASGITransport(app=app), base_url="http://test") as client:
        resp = await client.get("/v1/safety/config")
    assert resp.status_code == 200
    data = resp.json()
    assert "com.phonepe.app" in data["sensitive_packages"]
    assert "com.digilocker.android" in data["sensitive_packages"]
    assert "com.anydesk.anydeskandroid" in data["remote_access_packages"]
    assert "com.teamviewer.quicksupport.market" in data["remote_access_packages"]
    assert "otp" in data["sensitive_keywords"]
