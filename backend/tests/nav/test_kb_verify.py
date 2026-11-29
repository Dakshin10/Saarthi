"""KB Phase 4 tests: host-side replay verifier, mock driver, coverage matrix, verify-results."""
from __future__ import annotations

import asyncio
import sys
from pathlib import Path

from fastapi.testclient import TestClient
from sqlalchemy import select

import app.db.database as db_mod
from app.core.auth import mint_admin_jwt, mint_device_jwt
from app.core.config import get_settings
from app.db.database import init_db
from app.db.models import NavDestinationRow, NavVerifyRunRow
from app.main import create_app
from app.nav.seed_importer import import_kb_seed

_REPO_ROOT = Path(__file__).resolve().parents[3]
if str(_REPO_ROOT) not in sys.path:
    sys.path.insert(0, str(_REPO_ROOT))
if "tools" in sys.modules and not str(getattr(sys.modules["tools"], "__file__", "")).startswith(
    str(_REPO_ROOT)
):
    sys.modules.pop("tools", None)

from tools.kb_verify.cli import run_mock_suite  # noqa: E402
from tools.kb_verify.coverage_matrix import (  # noqa: E402
    build_coverage_from_seed,
    render_coverage_markdown,
)
from tools.kb_verify.driver import MockDeviceDriver, ScreenDump, UiElement  # noqa: E402
from tools.kb_verify.runner import ReplayRunner  # noqa: E402


def test_mock_replay_pass_and_fail_postcondition() -> None:
    screens = [
        ScreenDump(
            package="com.android.settings",
            elements=[UiElement(resource_id="com.android.settings:id/display", text="Display")],
        ),
        ScreenDump(
            package="com.android.settings",
            elements=[UiElement(text="Font size and style")],
        ),
        ScreenDump(
            package="com.android.settings",
            elements=[UiElement(text="Preview"), UiElement(text="Large")],
        ),
    ]
    runner = ReplayRunner(MockDeviceDriver(screens))
    steps = [
        {
            "step_type": "tap",
            "view_id": "com.android.settings:id/display",
            "labels": ["Display"],
            "expected_after": {
                "package": "com.android.settings",
                "any_of_labels": ["Font size and style"],
            },
        },
        {
            "step_type": "tap",
            "labels": ["Font size and style"],
            "expected_after": {
                "package": "com.android.settings",
                "any_of_labels": ["Preview"],
            },
        },
    ]
    ok_res = runner.run(
        destination_id="seed.sys.font_size.samsung.en",
        package="com.android.settings",
        steps=steps,
    )
    assert ok_res.passed is True
    assert len(ok_res.step_results) == 2

    # Postcondition mismatch causes structured failure
    bad_runner = ReplayRunner(MockDeviceDriver(screens))
    bad_steps = [
        {
            "step_type": "tap",
            "labels": ["Display"],
            "expected_after": {
                "package": "com.android.settings",
                "any_of_labels": ["Nonexistent Label"],
            },
        }
    ]
    fail_res = bad_runner.run(
        destination_id="seed.sys.font_size.samsung.en",
        package="com.android.settings",
        steps=bad_steps,
    )
    assert fail_res.passed is False
    assert fail_res.error_reason is not None


def test_verify_results_endpoint_updates_counters_and_matrix(tmp_path) -> None:
    old_url = get_settings().database_url
    get_settings().database_url = f"sqlite+aiosqlite:///{tmp_path / 'kb_p4.db'}"
    db_mod._engine = None
    db_mod._session_factory = None
    try:
        asyncio.run(init_db(drop_first=True))
        factory = db_mod.get_session_factory()

        async def _seed() -> str:
            async with factory() as db:
                await import_kb_seed(db, compute_embeddings=False)
                await db.commit()
                dest = (
                    await db.execute(
                        select(NavDestinationRow).where(
                            NavDestinationRow.seed_task_id == "sys.font_size",
                            NavDestinationRow.oem == "samsung",
                        )
                    )
                ).scalars().first()
                assert dest is not None
                return dest.id

        dest_id = asyncio.run(_seed())
        seed_path = (
            _REPO_ROOT / "backend" / "app" / "recipes" / "seed" / "saarthi_kb_seed_v1.json"
        )
        suite_results = run_mock_suite(seed_path, oem="samsung", limit=2)
        assert len(suite_results) == 2
        assert all(r.passed for r in suite_results)

        matrix_md = render_coverage_markdown(build_coverage_from_seed(seed_path))
        assert "# Saarthi Knowledge Base Coverage Matrix" in matrix_md
        assert "sys.font_size" in matrix_md

        payload = {
            "destination_id": dest_id,
            "package": "com.android.settings",
            "oem_family": "samsung",
            "ui_locale": "en-IN",
            "app_version_code": 14002,
            "os_build": "UP1A.231005",
            "passed": True,
            "total_duration_ms": 1250,
            "step_results": [{"step_index": 1, "step_type": "tap", "passed": True}],
        }

        with TestClient(create_app()) as client:
            assert client.post("/v1/nav/verify-results", json=payload).status_code == 401
            dev_tok, _ = mint_device_jwt("inst_dev")
            assert (
                client.post(
                    "/v1/nav/verify-results",
                    headers={"Authorization": f"Bearer {dev_tok}"},
                    json=payload,
                ).status_code
                == 403
            )
            admin_tok, _ = mint_admin_jwt("verifier")
            r_ok = client.post(
                "/v1/nav/verify-results",
                headers={"Authorization": f"Bearer {admin_tok}"},
                json=payload,
            )
            assert r_ok.status_code == 201
            body = r_ok.json()
            assert body["passed"] is True
            assert body["replay_pass_count"] == 1

        async def _check_db() -> None:
            async with factory() as db:
                runs = (await db.execute(select(NavVerifyRunRow))).scalars().all()
                assert len(runs) == 1
                dest = (
                    await db.execute(
                        select(NavDestinationRow).where(NavDestinationRow.id == dest_id)
                    )
                ).scalar_one()
                assert dest.replay_pass_count == 1
                assert dest.last_replay_at is not None

        asyncio.run(_check_db())
    finally:
        if db_mod._engine is not None:
            asyncio.run(db_mod._engine.dispose())
        db_mod._engine = None
        db_mod._session_factory = None
        get_settings().database_url = old_url


def test_mobile_main_has_zero_auto_tap_or_uiautomator_code() -> None:
    mobile_main = _REPO_ROOT / "mobile" / "android" / "app" / "src" / "main"
    forbidden = ("uiautomator", "UiDevice", "performAction(AccessibilityNodeInfo.ACTION_CLICK")
    for kt_file in mobile_main.rglob("*.kt"):
        text = kt_file.read_text(encoding="utf-8", errors="ignore")
        for token in forbidden:
            assert token not in text, f"{kt_file} must not contain '{token}'"
