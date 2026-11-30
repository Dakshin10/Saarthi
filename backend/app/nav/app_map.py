"""
App-map planner: plans over a crawled navigation map of a real app.

Maps live in app/nav/app_maps/<package>.json and are produced by tools/app_crawler/crawl_app.py
(read-only ADB crawl). The LLM only *chooses the destination control* that satisfies the user's
goal; the route to it is computed deterministically from the map's edges, so every step targets
a label that really exists in the app.
"""
from __future__ import annotations

import contextlib
import json
import uuid
from collections import deque
from dataclasses import dataclass
from functools import lru_cache
from pathlib import Path
from typing import Any

from app.agent.schemas import (
    AssistSpec,
    Plan,
    PostconditionAnyOfLabels,
    PostconditionPackage,
    StepSpec,
    TargetSpec,
)
from app.core.config import get_settings
from app.core.logging import get_logger
from app.llm import get_llm_client

log = get_logger(__name__)

_MAPS_DIR = Path(__file__).parent / "app_maps"
_MAX_CANDIDATES = 400
_MIN_CONFIDENCE = 0.45
_HOME_PAGE = "home"

_PICK_SCHEMA: dict[str, Any] = {
    "type": "object",
    "properties": {
        "target_id": {"type": "string"},
        "confidence": {"type": "number"},
    },
    "required": ["target_id", "confidence"],
    "additionalProperties": False,
}

_RUNTIME_CAPTIONS = {
    "list_item": "Tap the chat or name of the person",
}


@dataclass(frozen=True)
class MapControl:
    cid: str
    page_id: str
    label: str
    region: str | None
    toggle: bool
    runtime: str | None = None


@lru_cache(maxsize=16)
def load_app_map(package: str) -> dict[str, Any] | None:
    path = _MAPS_DIR / f"{package}.json"
    if not path.is_file():
        return None
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        log.warning("app_map_unreadable", package=package)
        return None


def has_app_map(package: str | None) -> bool:
    return bool(package) and load_app_map(str(package)) is not None


def _head(label: str) -> str:
    """'Calls, ongoing call' -> 'Calls' (apps append live state after a comma)."""
    return label.split(",")[0].strip()


def _controls(app_map: dict[str, Any]) -> list[MapControl]:
    out: list[MapControl] = []
    for pid, page in app_map.get("pages", {}).items():
        seen: set[str] = set()
        for idx, c in enumerate(page.get("controls", [])):
            label = str(c.get("label") or "").strip()
            key = _head(label).lower()
            if not label or key in seen:
                continue
            seen.add(key)
            out.append(MapControl(
                cid=f"{pid}#{idx}", page_id=pid, label=label, region=c.get("region"),
                toggle=bool(c.get("toggle")), runtime=c.get("runtime"),
            ))
    return out[:_MAX_CANDIDATES]


def _page_titles(app_map: dict[str, Any]) -> dict[str, str]:
    titles: dict[str, str] = {}
    for pid, page in app_map.get("pages", {}).items():
        path = [_head(p) for p in page.get("path", []) if p]
        titles[pid] = " > ".join(path) if path else "Home"
    return titles


def _route(app_map: dict[str, Any], dest_page: str) -> list[dict[str, Any]] | None:
    """Shortest edge path from home to dest_page (BFS)."""
    if dest_page == _HOME_PAGE:
        return []
    adj: dict[str, list[dict[str, Any]]] = {}
    for e in app_map.get("edges", []):
        adj.setdefault(str(e["from"]), []).append(e)
    prev: dict[str, dict[str, Any]] = {}
    q: deque[str] = deque([_HOME_PAGE])
    seen = {_HOME_PAGE}
    while q:
        cur = q.popleft()
        for e in adj.get(cur, []):
            nxt = str(e["to"])
            if nxt in seen:
                continue
            seen.add(nxt)
            prev[nxt] = e
            if nxt == dest_page:
                path: list[dict[str, Any]] = []
                node = nxt
                while node != _HOME_PAGE:
                    edge = prev[node]
                    path.append(edge)
                    node = str(edge["from"])
                return list(reversed(path))
            q.append(nxt)
    return None


def _region_of(app_map: dict[str, Any], page_id: str, label: str) -> str | None:
    for c in app_map.get("pages", {}).get(page_id, {}).get("controls", []):
        if c.get("label") == label:
            return c.get("region")
    return None


def _tap_step(idx: int, label: str, region: str | None, package: str,
              runtime: str | None = None, toggle: bool = False) -> StepSpec:
    if runtime:
        cap = _RUNTIME_CAPTIONS.get(runtime, "Tap the item you want")
        target = TargetSpec(labels=[], roles=[runtime], region_hint="middle_center",
                            package=package)
    else:
        head = _head(label)
        cap = f"{'Turn on' if toggle else 'Tap'} {head}"
        target = TargetSpec(labels=list(dict.fromkeys([label, head])), region_hint=region,
                            package=package)
    return StepSpec(
        step_id=f"map_{idx}",
        instruction_key=f"map_{idx}",
        target_spec=target,
        speech_text=f"{cap}.",
        caption_text=cap,
        expected_after=PostconditionPackage(package=package),
    )


def _chain_postconditions(steps: list[StepSpec], package: str) -> list[StepSpec]:
    """A step is done when the NEXT step's control is on screen (package alone is too weak:
    e.g. 'pick a chat' would complete instantly on the app's home screen)."""
    chained: list[StepSpec] = []
    for i, step in enumerate(steps):
        nxt = steps[i + 1] if i + 1 < len(steps) else None
        if nxt is not None and nxt.target_spec.labels and step.assist is None:
            post = PostconditionAnyOfLabels(
                any_of_labels=list(nxt.target_spec.labels), package=package,
            )
            chained.append(step.model_copy(update={"expected_after": post}))
        else:
            chained.append(step)
    return chained


def _build_plan(app_map: dict[str, Any], target: MapControl, goal: str,
                current_package: str | None) -> Plan | None:
    package = str(app_map["package"])
    route = _route(app_map, target.page_id)
    if route is None:
        return None
    steps: list[StepSpec] = []
    if current_package != package:
        app_label = str(app_map.get("app_label") or package.rsplit(".", 1)[-1].title())
        steps.append(StepSpec(
            step_id="map_open",
            instruction_key="open_app",
            target_spec=TargetSpec(labels=[app_label], package=package),
            speech_text=f"Let's open {app_label}.",
            caption_text=f"Open {app_label}",
            expected_after=PostconditionPackage(package=package),
            assist=AssistSpec(type="OPEN_APP", package=package),
        ))
    for e in route:
        lbl = str(e.get("label") or "")
        steps.append(_tap_step(
            len(steps) + 1, lbl, _region_of(app_map, str(e["from"]), lbl),
            package, runtime=e.get("runtime"),
        ))
    steps.append(_tap_step(len(steps) + 1, target.label, target.region, package,
                           runtime=target.runtime, toggle=target.toggle))
    steps = _chain_postconditions(steps, package)
    return Plan(
        plan_id=f"plan_{uuid.uuid4().hex[:12]}",
        recipe_id=f"appmap.{package}.{target.cid}",
        plan_version=1,
        goal=goal,
        app_package=package,
        steps=steps,
        completion_check=PostconditionPackage(package=package),
    )


def _catalog(controls: list[MapControl], titles: dict[str, str]) -> str:
    return "\n".join(
        f"{c.cid} | {titles.get(c.page_id, c.page_id)} | {c.label}"
        + (" (switch)" if c.toggle else "")
        + (" (user picks one)" if c.runtime else "")
        for c in controls
    )


async def plan_from_app_map(
    *,
    package: str,
    goal: str,
    current_package: str | None = None,
) -> tuple[Plan, float] | None:
    """Pick the destination control for `goal` from the crawled map and route to it."""
    app_map = load_app_map(package)
    if app_map is None or not goal.strip():
        return None
    controls = _controls(app_map)
    by_id = {c.cid: c for c in controls}
    prompt = (
        f"User goal (any language): {goal}\n"
        f"App: {package}\n"
        "Below is every control in this app as 'id | screen | control'. Pick the ONE control "
        "the user must finally tap to do exactly what they asked (the destination, not the "
        "first step). Prefer the most direct control. If the goal involves a person (call, "
        "message), pick the control that starts that action: a call/message control on a "
        "person's screen if listed, otherwise the button that starts a new call or chat (the "
        "user picks the person next). If the exact setting is not listed, pick the screen "
        "entry that contains it (e.g. the settings section it belongs to). "
        "If nothing fits, return target_id='none'.\n"
        f"{_catalog(controls, _page_titles(app_map))}"
    )
    raw: dict[str, Any] | None = None
    with contextlib.suppress(Exception):
        raw = await get_llm_client().structured(
            prompt,
            _PICK_SCHEMA,
            tier="fast",
            reasoning_effort="low",
            timeout_seconds=get_settings().llm_intent_timeout_seconds,
            schema_name="app_map_pick",
        )
    if not raw:
        return None
    target = by_id.get(str(raw.get("target_id") or "").strip())
    conf = float(raw.get("confidence") or 0.0)
    if target is None or conf < _MIN_CONFIDENCE:
        log.info("app_map_no_target", package=package, picked=raw.get("target_id"), conf=conf)
        return None
    plan = _build_plan(app_map, target, goal, current_package)
    if plan is None:
        log.info("app_map_unreachable", package=package, target=target.cid)
        return None
    log.info("app_map_plan", package=package, target=target.label, steps=len(plan.steps))
    return plan, conf
