"""Layer 2 Live Screen Agent — one grounded element-id step at a time (Phase 6)."""
from __future__ import annotations

import asyncio
import hashlib
import json
import time
from typing import Any, Literal, cast

from app.agent.nodes.respond import lint_speech_text
from app.agent.schemas import (
    AskDirective,
    CompleteDirective,
    Element,
    GuideStepDirective,
    LiveAgentDecision,
    ScreenSnapshot,
    ScrollHintDirective,
    SpeakDirective,
)
from app.agent.state import SessionState
from app.core.config import get_settings
from app.core.logging import get_logger
from app.integrations.embedder import GeminiRateLimitedError, _is_rate_limit_error
from app.safety.policy import veto_step_reason

log = get_logger(__name__)

_COORDINATE_FORBIDDEN_KEYS = frozenset(
    {"x", "y", "cx", "cy", "bounds", "coords", "coordinates", "point", "tap_xy"}
)


def goal_embedding_bucket(goal: str) -> str:
    """Deterministic bucket key for caching similar user goals."""
    tokens = sorted({tok for tok in goal.lower().split() if tok})
    joined = " ".join(tokens) if tokens else goal.strip().lower()
    return hashlib.sha256(joined.encode("utf-8")).hexdigest()[:16]


class LiveAgentCache:
    """TTL cache keyed by (package, app_version, oem, android_sdk, fingerprint, goal_bucket)."""

    def __init__(self, ttl_seconds: int = 3600) -> None:
        self._ttl = ttl_seconds
        self._store: dict[
            tuple[str, str, str, int, str, str], tuple[LiveAgentDecision, float]
        ] = {}

    def get(
        self,
        package: str,
        app_version: str,
        screen_fingerprint: str,
        goal_bucket: str,
        *,
        oem: str = "",
        android_sdk: int = 0,
    ) -> LiveAgentDecision | None:
        key = (package, app_version, oem, android_sdk, screen_fingerprint, goal_bucket)
        entry = self._store.get(key)
        if entry is None:
            return None
        decision, exp = entry
        if exp <= time.monotonic():
            self._store.pop(key, None)
            return None
        return decision

    def put(
        self,
        package: str,
        app_version: str,
        screen_fingerprint: str,
        goal_bucket: str,
        decision: LiveAgentDecision,
        *,
        oem: str = "",
        android_sdk: int = 0,
        ttl_seconds: int | None = None,
    ) -> None:
        key = (package, app_version, oem, android_sdk, screen_fingerprint, goal_bucket)
        ttl = ttl_seconds if ttl_seconds is not None else self._ttl
        self._store[key] = (decision, time.monotonic() + max(1, ttl))

    def clear(self) -> None:
        self._store.clear()


_LIVE_CACHE = LiveAgentCache()


def get_live_agent_cache() -> LiveAgentCache:
    return _LIVE_CACHE


async def call_live_agent_model(
    prompt: str,
    timeout_seconds: float | None = None,
) -> dict[str, Any] | None:
    """Call Gemini Flash-class model with structured JSON output and low temperature."""
    settings = get_settings()
    timeout = (
        timeout_seconds
        if timeout_seconds is not None
        else settings.gemini_resolve_timeout_seconds
    )
    try:
        from google import genai
        from google.genai import types

        client = genai.Client(api_key=settings.gemini_api_key)
        cfg = types.GenerateContentConfig(
            temperature=settings.gemini_temperature,
            response_mime_type="application/json",
            response_schema=LiveAgentDecision.model_json_schema(),
        )

        async def _call() -> dict[str, Any] | None:
            resp = await asyncio.to_thread(
                client.models.generate_content,
                model=settings.gemini_model,
                contents=prompt,
                config=cfg,
            )
            text = getattr(resp, "text", None)
            if not text:
                return None
            return cast(dict[str, Any], json.loads(str(text)))

        return await asyncio.wait_for(_call(), timeout=timeout)
    except TimeoutError:
        log.warning("live_agent_timeout", timeout_seconds=timeout)
        return None
    except json.JSONDecodeError as exc:
        log.warning("live_agent_invalid_json", error=str(exc))
        return None
    except Exception as exc:
        if _is_rate_limit_error(exc):
            raise GeminiRateLimitedError("Gemini 429") from exc
        log.error("live_agent_error", error_type=type(exc).__name__)
        return None


def validate_live_decision(
    raw: dict[str, Any] | None,
    snapshot: ScreenSnapshot,
) -> tuple[LiveAgentDecision | None, str | None]:
    """
    Validate model output strictly:
    - Never accept raw coordinates from the model.
    - For tap, element_id must exist and be clickable (or via clickable_ancestor_id).
    """
    if raw is None:
        return None, "empty or invalid JSON response"

    bad_coords = _COORDINATE_FORBIDDEN_KEYS.intersection({k.lower() for k in raw})
    if bad_coords:
        return None, f"coordinates are forbidden in live agent output: {sorted(bad_coords)}"

    try:
        decision = LiveAgentDecision.model_validate(raw)
    except Exception as exc:
        return None, f"schema validation error: {exc}"

    elem_by_id: dict[str, Element] = {el.id: el for el in snapshot.elements}

    if decision.action == "tap":
        if not decision.element_id or decision.element_id not in elem_by_id:
            return None, f"element_id '{decision.element_id}' does not exist in snapshot"
        target = elem_by_id[decision.element_id]
        if not target.clickable:
            anc_id = target.clickable_ancestor_id
            if anc_id and anc_id in elem_by_id and elem_by_id[anc_id].clickable:
                decision = decision.model_copy(update={"element_id": anc_id})
            else:
                return None, f"element_id '{decision.element_id}' is not clickable"

    return decision, None


def _build_live_prompt(
    *,
    goal: str,
    language: str,
    snapshot: ScreenSnapshot,
    steps_done: list[str],
    high_level_plan: list[str] | None = None,
    oem: str = "",
    android_sdk: int = 0,
    retry_error: str | None = None,
) -> str:
    elements_payload = [
        {
            "id": el.id,
            "role": el.role.value,
            "text": el.text,
            "desc": el.desc,
            "view_id": el.view_id,
            "region": el.region.value,
            "clickable": el.clickable,
            "scrollable": el.scrollable,
            "clickable_ancestor_id": el.clickable_ancestor_id,
            "bounds_norm": el.bounds_norm,
        }
        for el in snapshot.elements
    ]
    hint_block = (
        "High-level route hint (live screen ALWAYS overrides conflicting hints): "
        f"{high_level_plan}\n"
        if high_level_plan
        else ""
    )
    err_block = (
        f"\nPREVIOUS ATTEMPT ERROR: {retry_error}\nFix this and pick a valid element_id."
        if retry_error
        else ""
    )
    return (
        "You are Saarthi's live screen guide for elderly smartphone users in India.\n"
        "Pick ONE next grounded action from the current redacted screen.\n"
        "Never output coordinates. Use only element_id values from Elements below.\n"
        "If the target option isn't on this screen, tap Search / Menu or scroll_down to find it.\n"
        "Keep instruction <= 15 words, plain words, no technical jargon.\n"
        f"Goal: {goal}\n"
        f"Language: {language}\n"
        f"App package: {snapshot.package}\n"
        f"Device OEM: {oem or 'generic'}, Android SDK: {android_sdk or 'unknown'}\n"
        f"Steps done so far: {steps_done}\n"
        f"{hint_block}"
        f"Elements: {json.dumps(elements_payload, ensure_ascii=False)}\n"
        "Return JSON matching: action (tap|scroll_down|scroll_up|user_types|done|ask_user), "
        "element_id, instruction, expected_change, step_estimate, confidence (0..1)."
        f"{err_block}"
    )


def _decision_to_directive(
    decision: LiveAgentDecision,
    snapshot: ScreenSnapshot,
    state: SessionState,
) -> dict[str, Any]:
    settings = get_settings()
    if (
        decision.confidence < settings.live_agent_confidence_threshold
        or decision.action == "ask_user"
    ):
        q = lint_speech_text(decision.instruction)
        chips = [c.strip() for c in decision.options if c.strip()][:3] or ["Repeat", "Stop"]
        return AskDirective(
            speech_text=q,
            caption_text=q,
            chips=chips,
        ).model_dump()

    if decision.action == "done":
        msg = lint_speech_text(decision.instruction or f"{state.goal or 'Task'} done!")
        return CompleteDirective(speech_text=msg, caption_text=msg).model_dump()

    if decision.action in ("scroll_down", "scroll_up"):
        direction: Literal["up", "down"] = (
            "down" if decision.action == "scroll_down" else "up"
        )
        txt = lint_speech_text(decision.instruction)
        return ScrollHintDirective(
            direction=direction,
            speech_text=txt,
            caption_text=txt,
        ).model_dump()

    if decision.action == "user_types":
        txt = lint_speech_text(decision.instruction)
        return SpeakDirective(speech_text=txt, caption_text=txt).model_dump()

    # action == "tap"
    elem = next((e for e in snapshot.elements if e.id == decision.element_id), None)
    lbl = (elem.text or elem.desc) if elem else None
    veto = veto_step_reason(
        labels=[lbl] if lbl else [],
        caption_text=decision.instruction,
        package=snapshot.package,
    )
    if veto is not None:
        from app.agent.schemas import HoldDirective

        return HoldDirective(
            reason=veto,
            speech_text="Idhu mukkiyamana seyal. Neenga dhaan paathu thodanum.",
            caption_text="Restricted action — please review and tap yourself.",
        ).model_dump()

    txt = lint_speech_text(decision.instruction)
    return GuideStepDirective(
        snapshot_id=snapshot.snapshot_id,
        step_id=f"live_{len(state.steps_done) + 1}",
        step_index=len(state.steps_done) + 1,
        step_total=max(len(state.steps_done) + 1, 1),
        target_id=decision.element_id,
        speech_text=txt,
        caption_text=txt,
        plan_version=state.plan_version,
    ).model_dump()


async def live_agent_node(state: SessionState) -> dict[str, Any]:
    """Layer 2 live screen agent: picks one grounded element_id per turn with cache & retry."""
    if state.directive is not None or state.snapshot is None:
        return {}

    snap = ScreenSnapshot.model_validate(state.snapshot)
    goal = (state.goal or state.transcript or "").strip()
    if not goal:
        return {
            "directive": AskDirective(
                speech_text="Enna udhavi venum? Sollunga.",
                caption_text="What would you like help with?",
                chips=["Help", "Stop"],
            ).model_dump()
        }

    settings = get_settings()
    fingerprint = snap.screen_signature or snap.snapshot_id
    bucket = goal_embedding_bucket(goal)
    oem = state.oem or ""
    sdk = state.android_sdk
    cache = get_live_agent_cache()
    cached = cache.get(
        snap.package,
        state.app_version,
        fingerprint,
        bucket,
        oem=oem,
        android_sdk=sdk,
    )
    if cached is not None:
        decision, err = validate_live_decision(cached.model_dump(), snap)
        if decision is not None:
            directive = _decision_to_directive(decision, snap, state)
            instr_lint = lint_speech_text(decision.instruction)
            step_note = f"{decision.action}:{decision.element_id or ''}:{instr_lint}"
            return {
                "phase": "done" if decision.action == "done" else "guiding",
                "live_agent_active": True,
                "steps_done": [*state.steps_done, step_note],
                "directive": directive,
            }

    gemini_calls = state.gemini_calls
    hint = state.high_level_plan or None
    prompt1 = _build_live_prompt(
        goal=goal,
        language=state.prefs.language,
        snapshot=snap,
        steps_done=state.steps_done,
        high_level_plan=hint,
        oem=oem,
        android_sdk=sdk,
    )
    raw1 = await call_live_agent_model(prompt1)
    gemini_calls += 1
    decision, err = validate_live_decision(raw1, snap)

    if decision is None:
        prompt2 = _build_live_prompt(
            goal=goal,
            language=state.prefs.language,
            snapshot=snap,
            steps_done=state.steps_done,
            high_level_plan=hint,
            oem=oem,
            android_sdk=sdk,
            retry_error=err,
        )
        raw2 = await call_live_agent_model(prompt2)
        gemini_calls += 1
        decision, err = validate_live_decision(raw2, snap)

    if decision is None:
        return {
            "gemini_calls": gemini_calls,
            "live_agent_active": True,
            "directive": AskDirective(
                speech_text="Screen-la edha thodanum-nu theriyala. Konjam sollunga.",
                caption_text="I'm not sure which button to tap. Could you clarify?",
                chips=["Scroll down", "Back", "Stop"],
            ).model_dump(),
        }

    if decision.confidence >= settings.live_agent_confidence_threshold:
        cache.put(
            snap.package,
            state.app_version,
            fingerprint,
            bucket,
            decision,
            oem=oem,
            android_sdk=sdk,
            ttl_seconds=settings.live_agent_cache_ttl_seconds,
        )

    directive = _decision_to_directive(decision, snap, state)
    instr_lint = lint_speech_text(decision.instruction)
    step_note = f"{decision.action}:{decision.element_id or ''}:{instr_lint}"
    return {
        "gemini_calls": gemini_calls,
        "phase": "done" if decision.action == "done" else "guiding",
        "live_agent_active": True,
        "steps_done": [*state.steps_done, step_note],
        "directive": directive,
    }
