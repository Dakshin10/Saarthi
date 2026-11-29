"""CLI entry point for host-side KB verification & coverage matrix generation."""
from __future__ import annotations

import argparse
import json
import os
import urllib.request
from pathlib import Path
from typing import Any

from tools.kb_verify.coverage_matrix import build_coverage_from_seed, render_coverage_markdown
from tools.kb_verify.driver import DeviceInfo, MockDeviceDriver, ScreenDump, UiElement
from tools.kb_verify.runner import (
    ReplayRunner,
    VerifyRunResult,
    _resolve_placeholder_label,
    load_dummy_fixtures,
)

DEFAULT_SEED = (
    Path(__file__).resolve().parents[2]
    / "backend"
    / "app"
    / "recipes"
    / "seed"
    / "saarthi_kb_seed_v1.json"
)


def _post_verify_result(
    backend_url: str, admin_token: str, payload: dict[str, Any]
) -> dict[str, Any]:
    data = json.dumps(payload).encode("utf-8")
    req = urllib.request.Request(
        f"{backend_url.rstrip('/')}/v1/nav/verify-results",
        data=data,
        method="POST",
        headers={
            "Content-Type": "application/json",
            "Authorization": f"Bearer {admin_token}",
        },
    )
    with urllib.request.urlopen(req, timeout=10) as resp:  # noqa: S310
        return json.loads(resp.read().decode("utf-8"))  # type: ignore[no-any-return]


def _pick_variant(variants: list[dict[str, Any]], oem: str) -> dict[str, Any] | None:
    for item in variants:
        if str(item.get("oem", "")).lower() == oem.lower():
            return item
    for item in variants:
        if str(item.get("oem", "")).lower() in ("any", "generic"):
            return item
    return variants[0] if variants else None


def run_mock_suite(
    seed_path: Path,
    *,
    oem: str = "samsung",
    locale: str = "en-IN",
    limit: int | None = None,
) -> list[VerifyRunResult]:
    raw = json.loads(seed_path.read_text(encoding="utf-8"))
    results: list[VerifyRunResult] = []
    for task in raw.get("tasks", []):
        task_id = str(task.get("id", "unknown"))
        variants: list[dict[str, Any]] = list(task.get("variants") or [])
        variant = _pick_variant(variants, oem)
        if variant is None:
            continue
        pkg = (task.get("packages") or ["com.android.settings"])[0]
        raw_steps = variant.get("steps") or []
        parsed_steps: list[dict[str, Any]] = []
        screens: list[ScreenDump] = []
        for s in raw_steps:
            step_type = "tap"
            labels: list[str] = []
            for key in ("tap", "toggle", "adjust", "hold", "scroll_until", "swipe", "user_types"):
                if key in s:
                    step_type = key
                    val = s[key]
                    if isinstance(val, list):
                        labels = [str(x) for x in val]
                    elif isinstance(val, str):
                        labels = [val]
                    break
            raw_lbl = labels[0] if labels else "Target"
            lbl_text = _resolve_placeholder_label(raw_lbl, load_dummy_fixtures())
            screens.append(
                ScreenDump(
                    package=pkg,
                    elements=[UiElement(text=lbl_text, content_desc=lbl_text)],
                )
            )
            parsed_steps.append(
                {
                    "step_type": step_type,
                    "labels": labels,
                    "expected_after": {"package": pkg},
                }
            )
        screens.append(
            ScreenDump(
                package=pkg,
                elements=[
                    UiElement(text=lbl, content_desc=lbl)
                    for lbl in variant.get("done_when", [])
                ],
            )
        )
        driver = MockDeviceDriver(
            screens,
            device_info=DeviceInfo(
                oem_family=oem,
                os_skin="mock",
                os_build="MOCK_BUILD",
                ui_locale=locale,
                app_version_code=1,
            ),
        )
        runner = ReplayRunner(driver)
        res = runner.run(
            destination_id=f"seed.{task_id}.{oem}.en",
            package=pkg,
            steps=parsed_steps,
        )
        results.append(res)
        if limit is not None and len(results) >= limit:
            break
    return results


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Saarthi Host-Side KB Replay Verifier")
    parser.add_argument(
        "--mock", action="store_true", help="Run against deterministic mock fixtures"
    )
    parser.add_argument("--serial", default=None, help="ADB device serial for uiautomator2")
    parser.add_argument("--oem", default="samsung", help="Target OEM family")
    parser.add_argument("--locale", default="en-IN", help="Target UI locale")
    parser.add_argument("--seed", type=Path, default=DEFAULT_SEED)
    parser.add_argument("--out-matrix", type=Path, default=Path("eval/kb_coverage.md"))
    parser.add_argument("--backend-url", default=os.environ.get("SAARTHI_BACKEND_URL", ""))
    parser.add_argument("--admin-token", default=os.environ.get("SAARTHI_ADMIN_JWT", ""))
    parser.add_argument("--limit", type=int, default=None)
    args = parser.parse_args(argv)

    if args.mock:
        results = run_mock_suite(args.seed, oem=args.oem, locale=args.locale, limit=args.limit)
        passed = sum(1 for r in results if r.passed)
        print(f"Mock replay verified {passed}/{len(results)} destinations.")
    else:
        from tools.kb_verify.driver import UiAutomator2Driver

        _driver = UiAutomator2Driver(serial=args.serial)
        results = []
        print("Connected live UiAutomator2 driver:", _driver.get_device_info())

    if args.backend_url and args.admin_token and results:
        for res in results:
            _post_verify_result(args.backend_url, args.admin_token, res.to_api_payload())

    rows = build_coverage_from_seed(args.seed)
    md = render_coverage_markdown(rows)
    args.out_matrix.parent.mkdir(parents=True, exist_ok=True)
    args.out_matrix.write_text(md, encoding="utf-8")
    print(f"Wrote coverage matrix -> {args.out_matrix} ({len(rows)} rows)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
