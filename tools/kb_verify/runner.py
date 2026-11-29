"""Host-side replay runner verifying KB steps and postconditions."""
from __future__ import annotations

import json
import re
import time
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

from tools.kb_verify.driver import DeviceDriver, ScreenDump, UiElement

_FIXTURES_PATH = Path(__file__).resolve().parent / "dummy_fixtures.json"
_PLACEHOLDER_RE = re.compile(r"<([^>]+)>")


def load_dummy_fixtures() -> dict[str, str]:
    raw = json.loads(_FIXTURES_PATH.read_text(encoding="utf-8"))
    return {str(k): str(v) for k, v in raw.items()}


def _normalize_label(s: str | None) -> str:
    if not s:
        return ""
    return re.sub(r"\s+", " ", s).strip().lower()


def _resolve_placeholder_label(label: str, fixtures: dict[str, str]) -> str:
    m = _PLACEHOLDER_RE.search(label)
    if not m:
        return label
    key = m.group(1).strip().lower()
    if "contact" in key:
        return fixtures.get("contact_row", "Test Contact A")
    if "chat" in key:
        return fixtures.get("chat_row", "Test Contact A")
    if "network" in key or "wifi" in key or "wi-fi" in key:
        return fixtures.get("network_row", "Saarthi_Test_WiFi")
    if "photo" in key or "image" in key or "video" in key:
        return fixtures.get("media_item", "sample_photo_01.jpg")
    return fixtures.get("default_value", "Saarthi_Test_Item")


def _find_matching_element(
    dump: ScreenDump,
    step: dict[str, Any],
    fixtures: dict[str, str],
) -> UiElement | None:
    view_id = step.get("view_id")
    content_desc = step.get("content_desc")
    labels_raw: list[str] = list(step.get("labels") or [])
    expanded_labels = [_resolve_placeholder_label(lbl, fixtures) for lbl in labels_raw]

    # Selector chain order: view_id -> content_desc -> localized/exact labels -> substring
    if view_id:
        for el in dump.elements:
            if el.resource_id == view_id:
                return el
    if content_desc:
        norm_desc = _normalize_label(content_desc)
        for el in dump.elements:
            if _normalize_label(el.content_desc) == norm_desc:
                return el
    for cand in expanded_labels:
        norm_cand = _normalize_label(cand)
        if not norm_cand:
            continue
        for el in dump.elements:
            if norm_cand in (_normalize_label(el.text), _normalize_label(el.content_desc)):
                return el
    for cand in expanded_labels:
        norm_cand = _normalize_label(cand)
        if len(norm_cand) < 4:
            continue
        for el in dump.elements:
            el_txt = _normalize_label(el.text or el.content_desc)
            if norm_cand in el_txt:
                return el
    return None


def _check_postcondition(
    dump: ScreenDump, expected_after: dict[str, Any] | None
) -> tuple[bool, str]:
    if not expected_after:
        return True, ""
    exp_pkg = expected_after.get("package")
    if exp_pkg and dump.package and dump.package != exp_pkg:
        return False, f"expected package {exp_pkg}, got {dump.package}"
    exp_labels: list[str] = list(expected_after.get("any_of_labels") or [])
    if exp_labels:
        screen_texts = {
            _normalize_label(el.text or el.content_desc)
            for el in dump.elements
            if (el.text or el.content_desc)
        }
        matched = any(_normalize_label(lbl) in screen_texts for lbl in exp_labels)
        if not matched:
            return False, f"none of postcondition labels {exp_labels} appeared"
    return True, ""


@dataclass
class VerifyStepResult:
    step_index: int
    step_type: str
    passed: bool
    matched_selector: str | None = None
    error_reason: str | None = None

    def to_dict(self) -> dict[str, Any]:
        return {
            "step_index": self.step_index,
            "step_type": self.step_type,
            "passed": self.passed,
            "matched_selector": self.matched_selector,
            "error_reason": self.error_reason,
        }


@dataclass
class VerifyRunResult:
    destination_id: str
    package: str
    oem_family: str
    ui_locale: str
    app_version_code: int | None
    os_build: str | None
    passed: bool
    total_duration_ms: int
    step_results: list[VerifyStepResult] = field(default_factory=list)
    error_reason: str | None = None

    def to_api_payload(self) -> dict[str, Any]:
        return {
            "destination_id": self.destination_id,
            "package": self.package,
            "oem_family": self.oem_family,
            "ui_locale": self.ui_locale,
            "app_version_code": self.app_version_code,
            "os_build": self.os_build,
            "passed": self.passed,
            "total_duration_ms": self.total_duration_ms,
            "step_results": [s.to_dict() for s in self.step_results],
            "error_reason": self.error_reason,
        }


class ReplayRunner:
    """Replays a KB destination's steps over a DeviceDriver using safe test fixtures."""

    def __init__(
        self,
        driver: DeviceDriver,
        *,
        fixtures: dict[str, str] | None = None,
        max_scrolls_per_step: int = 3,
    ) -> None:
        self.driver = driver
        self.fixtures = fixtures if fixtures is not None else load_dummy_fixtures()
        self.max_scrolls_per_step = max_scrolls_per_step

    def run(
        self,
        *,
        destination_id: str,
        package: str,
        steps: list[dict[str, Any]],
        fast_path_action: str | None = None,
    ) -> VerifyRunResult:
        t0 = time.monotonic()
        info = self.driver.get_device_info(package)
        if fast_path_action:
            self.driver.launch_intent(fast_path_action)
        else:
            self.driver.launch_package(package)

        step_results: list[VerifyStepResult] = []
        for idx, step in enumerate(steps, start=1):
            step_type = str(step.get("step_type", "tap"))
            expected_after = step.get("expected_after")

            if step_type == "swipe":
                self.driver.swipe(str(step.get("direction", "down")))
                after_dump = self.driver.dump_hierarchy()
                ok, reason = _check_postcondition(after_dump, expected_after)
                step_results.append(VerifyStepResult(idx, step_type, ok, "swipe", reason or None))
                if not ok:
                    return self._finish(
                        destination_id, package, info, t0, step_results, passed=False, err=reason
                    )
                continue

            if step_type == "user_types":
                typed = self.fixtures.get("typed_query", "font size")
                self.driver.input_text(typed)
                after_dump = self.driver.dump_hierarchy()
                ok, reason = _check_postcondition(after_dump, expected_after)
                step_results.append(VerifyStepResult(idx, step_type, ok, "input", reason or None))
                if not ok:
                    return self._finish(
                        destination_id, package, info, t0, step_results, passed=False, err=reason
                    )
                continue

            # tap / toggle / adjust / hold / scroll_until
            dump = self.driver.dump_hierarchy()
            matched = _find_matching_element(dump, step, self.fixtures)
            scrolls = 0
            while matched is None and scrolls < self.max_scrolls_per_step:
                self.driver.scroll_down()
                scrolls += 1
                dump = self.driver.dump_hierarchy()
                matched = _find_matching_element(dump, step, self.fixtures)

            if matched is None:
                err = f"step {idx} selector not found: {step.get('labels') or step.get('view_id')}"
                step_results.append(VerifyStepResult(idx, step_type, False, None, err))
                return self._finish(
                    destination_id, package, info, t0, step_results, passed=False, err=err
                )

            if step_type == "hold":
                self.driver.hold_element(matched)
            else:
                self.driver.tap_element(matched)

            after_dump = self.driver.dump_hierarchy()
            ok, reason = _check_postcondition(after_dump, expected_after)
            sel_used = matched.resource_id or matched.text or matched.content_desc
            step_results.append(
                VerifyStepResult(idx, step_type, ok, sel_used, reason or None)
            )
            if not ok:
                return self._finish(
                    destination_id, package, info, t0, step_results, passed=False, err=reason
                )

        return self._finish(
            destination_id, package, info, t0, step_results, passed=True, err=None
        )

    @staticmethod
    def _finish(
        destination_id: str,
        package: str,
        info: Any,
        t0: float,
        step_results: list[VerifyStepResult],
        *,
        passed: bool,
        err: str | None,
    ) -> VerifyRunResult:
        elapsed_ms = max(1, int((time.monotonic() - t0) * 1000))
        return VerifyRunResult(
            destination_id=destination_id,
            package=package,
            oem_family=info.oem_family,
            ui_locale=info.ui_locale,
            app_version_code=info.app_version_code,
            os_build=info.os_build,
            passed=passed,
            total_duration_ms=elapsed_ms,
            step_results=step_results,
            error_reason=err,
        )
