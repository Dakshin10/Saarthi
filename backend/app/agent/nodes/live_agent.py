"""Layer 2 Live Screen Agent — one grounded element-id step at a time (Phase 6)."""
from __future__ import annotations

import contextlib
import hashlib
import json
import time
from typing import Any, Literal

from app.agent.nodes.respond import lint_speech_text
from app.agent.schemas import (
    AskDirective,
    CompleteDirective,
    Element,
    GuideStepDirective,
    HoldDirective,
    LiveAgentDecision,
    ScreenSnapshot,
    ScrollHintDirective,
    SpeakDirective,
)
from app.agent.state import SessionState
from app.core.config import get_settings
from app.core.logging import get_logger
from app.db.database import get_session_factory
from app.integrations.embedder import GroqRateLimitedError
from app.integrations.groq_client import call_groq_structured
from app.nav.fingerprint import compute_fuzzy_fingerprint
from app.nav.memory import get_page_knowledge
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
    """TTL cache keyed by (pkg, app_version, oem, sdk, page_key, goal_bucket, step_index)."""

    def __init__(self, ttl_seconds: int = 3600) -> None:
        self._ttl = ttl_seconds
        self._store: dict[
            tuple[str, str, str, int, str, str, int], tuple[LiveAgentDecision, float]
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
        step_index: int = 0,
    ) -> LiveAgentDecision | None:
        key = (
            package,
            app_version,
            oem,
            android_sdk,
            screen_fingerprint,
            goal_bucket,
            step_index,
        )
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
        step_index: int = 0,
        ttl_seconds: int | None = None,
    ) -> None:
        key = (
            package,
            app_version,
            oem,
            android_sdk,
            screen_fingerprint,
            goal_bucket,
            step_index,
        )
        ttl = ttl_seconds if ttl_seconds is not None else self._ttl
        self._store[key] = (decision, time.monotonic() + max(1, ttl))

    def invalidate_package(self, package: str) -> int:
        keys = [k for k in self._store if k[0] == package]
        for k in keys:
            self._store.pop(k, None)
        return len(keys)

    def clear(self) -> None:
        self._store.clear()


_LIVE_CACHE = LiveAgentCache()


def get_live_agent_cache() -> LiveAgentCache:
    return _LIVE_CACHE


_LIVE_AGENT_SYSTEM_PREFIX = (
    "You are Saarthi's live screen guide for elderly smartphone users in India.\n"
    "Pick ONE next grounded action from the current redacted screen.\n"
    "Never output coordinates. Use only element_id values from Elements below.\n"
    "First read the screen: decide which page this is and whether it is on the shortest route "
    "to the user's exact goal.\n"
    "If this page is unrelated to the goal or the user went somewhere wrong, tap the Back / "
    "Navigate up / Close element and say plainly this is the wrong page and to go back.\n"
    "Universal strategy: match target label/icon first -> else tabs (including bottom "
    "navigation bar tabs) -> Search/magnifying glass -> three dots/more menu -> "
    "Settings/drawer -> scroll_down.\n"
    "Never open the more menu or Settings unless the goal is itself a setting.\n"
    "Also populate second_candidate_id if a strong backup clickable control exists.\n"
    "Keep instruction <= 15 words, plain words, no technical jargon.\n"
    "Return JSON matching: action (tap|scroll_down|scroll_up|user_types|done|ask_user), "
    "element_id, second_candidate_id, instruction, expected_change, step_estimate, "
    "confidence (0..1)."
)


async def call_live_agent_model(
    prompt: str,
    timeout_seconds: float | None = None,
) -> dict[str, Any] | None:
    """Call reasoning-tier Groq model with structured JSON output and low effort."""
    settings = get_settings()
    timeout = (
        timeout_seconds
        if timeout_seconds is not None
        else settings.llm_resolve_timeout_seconds
    )
    try:
        return await call_groq_structured(
            prompt,
            LiveAgentDecision.model_json_schema(),
            timeout_seconds=timeout,
            tier="reasoning",
            reasoning_effort="low",
            system_prefix=_LIVE_AGENT_SYSTEM_PREFIX,
            schema_name="live_agent_decision",
        )
    except GroqRateLimitedError:
        raise
    except Exception as exc:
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

    if decision.second_candidate_id is not None:
        sec_el = elem_by_id.get(decision.second_candidate_id)
        if sec_el is None:
            decision = decision.model_copy(update={"second_candidate_id": None})
        elif not sec_el.clickable:
            sec_anc = sec_el.clickable_ancestor_id
            if sec_anc and sec_anc in elem_by_id and elem_by_id[sec_anc].clickable:
                decision = decision.model_copy(update={"second_candidate_id": sec_anc})
            else:
                decision = decision.model_copy(update={"second_candidate_id": None})

    return decision, None


def _localized_medium_cue(language: str) -> str:
    if language.startswith("ta"):
        return " (இல்லையெனில் தேடல் அல்லது மூன்று புள்ளிகளைப் பார்க்கவும்)"
    if language.startswith("hi"):
        return " (न दिखे तो खोजें या तीन बिंदु देखें)"
    return " (or check Search or three dots if missing)"


def _localized_scroll_msg(language: str) -> tuple[str, str]:
    if language == "ta":
        return "கீழே தள்ளிப் பாருங்கள்.", "Scroll down to see more options"
    if language == "ta_mixed":
        return "Konjam keezha scroll pannunga.", "Scroll down to find the option"
    if language == "hi":
        return "नीचे स्क्रॉल करके देखें।", "Scroll down to see more options"
    return "Please scroll down to look for it.", "Scroll down to see more options"


def _localized_hold_msg(language: str) -> tuple[str, str]:
    if language == "ta":
        return (
            "இது முக்கியமான செயல். நீங்களே பார்த்துத் தொடவும்.",
            "முக்கியமான செயல் — நீங்களே சரிபார்த்து தொடவும்.",
        )
    if language == "hi":
        return (
            "यह संवेदनशील काम है। कृपया खुद जांच कर दबाएँ।",
            "संवेदनशील काम — कृपया स्वयं जांच कर आगे बढ़ें।",
        )
    if language == "ta_mixed":
        return (
            "Idhu mukkiyamana seyal. Neenga dhaan paathu thodanum.",
            "Restricted action — please review and tap yourself.",
        )
    return (
        "This is a sensitive action. Please check and tap yourself.",
        "Restricted action — please review and tap yourself.",
    )


def _build_live_prompt(
    *,
    goal: str,
    language: str,
    snapshot: ScreenSnapshot,
    steps_done: list[str],
    high_level_plan: list[str] | None = None,
    page_knowledge: dict[str, Any] | None = None,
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
    recent_steps = steps_done[-5:]
    hint_block = (
        "High-level route hint (live screen ALWAYS overrides conflicting hints): "
        f"{high_level_plan}\n"
        if high_level_plan
        else ""
    )
    pk_block = ""
    if page_knowledge and (
        page_knowledge.get("page_description")
        or page_knowledge.get("subtasks")
        or page_knowledge.get("elements")
    ):
        pk_desc = page_knowledge.get("page_description") or ""
        pk_sub = [
            s.get("title")
            for s in page_knowledge.get("subtasks", [])[:4]
            if s.get("title")
        ]
        pk_els = [
            e.get("label")
            for e in page_knowledge.get("elements", [])[:8]
            if e.get("label")
        ]
        pk_block = (
            f"Known page: {pk_desc} | Subtasks: {pk_sub} | Element labels: {pk_els}\n"
        )
    err_block = (
        f"\nPREVIOUS ATTEMPT ERROR: {retry_error}\nFix this and pick a valid element_id."
        if retry_error
        else ""
    )
    return (
        f"Goal: {goal}\n"
        f"Language: {language}\n"
        f"App package: {snapshot.package}\n"
        f"Device OEM: {oem or 'generic'}, Android SDK: {android_sdk or 'unknown'}\n"
        f"Can scroll down: {snapshot.can_scroll_down}\n"
        f"Recent steps (max 5): {recent_steps}\n"
        f"{pk_block}"
        f"{hint_block}"
        f"Elements: {json.dumps(elements_payload, ensure_ascii=False)}"
        f"{err_block}"
    )


def _decision_to_directive(
    decision: LiveAgentDecision,
    snapshot: ScreenSnapshot,
    state: SessionState,
) -> dict[str, Any]:
    settings = get_settings()
    lang = state.prefs.language
    low_band = min(0.55, settings.live_agent_confidence_threshold)

    if decision.action == "ask_user":
        q = lint_speech_text(decision.instruction)
        chips = [c.strip() for c in decision.options if c.strip()][:3] or ["Repeat", "Stop"]
        return AskDirective(
            speech_text=q,
            caption_text=q,
            chips=chips,
        ).model_dump()

    if decision.confidence < low_band:
        if snapshot.can_scroll_down:
            sp_scroll, cap_scroll = _localized_scroll_msg(lang)
            return ScrollHintDirective(
                direction="down",
                speech_text=lint_speech_text(sp_scroll),
                caption_text=cap_scroll,
            ).model_dump()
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
        hold_sp, hold_cap = _localized_hold_msg(lang)
        return HoldDirective(
            reason=veto,
            speech_text=hold_sp,
            caption_text=hold_cap,
        ).model_dump()

    speech = lint_speech_text(decision.instruction)
    caption = speech
    if decision.confidence < 0.80:
        caption = f"{speech}{_localized_medium_cue(lang)}"

    return GuideStepDirective(
        snapshot_id=snapshot.snapshot_id,
        step_id=f"live_{len(state.steps_done) + 1}",
        step_index=len(state.steps_done) + 1,
        step_total=max(len(state.steps_done) + 1, 1),
        target_id=decision.element_id,
        speech_text=speech,
        caption_text=caption,
        plan_version=state.plan_version,
    ).model_dump()


async def live_agent_node(state: SessionState) -> dict[str, Any]:
    """Layer 4 live screen agent: shortlist, stateful prompt, confidence bands, backup step."""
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
    fingerprint = snap.screen_signature or compute_fuzzy_fingerprint(snap.elements)
    page_key = fingerprint
    step_index = len(state.steps_done)
    bucket = goal_embedding_bucket(goal)
    oem = state.oem or ""
    sdk = state.android_sdk

    # Verify-then-advance: if screen stayed same, try backup candidate (0 extra LLM calls)
    last_tapped_id = (
        state.steps_done[-1].split(":")[1]
        if state.steps_done and ":" in state.steps_done[-1]
        else None
    )
    if (
        state.event_type == "SCREEN_CHANGED"
        and state.last_guided_page_key == page_key
        and state.last_second_candidate_id
        and state.last_second_candidate_id != last_tapped_id
    ):
        backup = next(
            (e for e in snap.elements if e.id == state.last_second_candidate_id),
            None,
        )
        if backup is not None and backup.clickable:
            lbl = (backup.text or backup.desc or "next option").strip()
            veto = veto_step_reason(
                labels=[lbl], caption_text=f"Tap {lbl}", package=snap.package
            )
            if veto is not None:
                hold_sp, hold_cap = _localized_hold_msg(state.prefs.language)
                return {
                    "live_agent_active": True,
                    "last_second_candidate_id": None,
                    "directive": HoldDirective(
                        reason=veto,
                        speech_text=hold_sp,
                        caption_text=hold_cap,
                    ).model_dump(),
                }
            sp = lint_speech_text(f"Try tapping {lbl}.")
            step_note = f"tap:{backup.id}:{sp}"
            new_steps = [*state.steps_done, step_note]
            return {
                "gemini_calls": state.gemini_calls,
                "phase": "guiding",
                "live_agent_active": True,
                "steps_done": new_steps,
                "last_step_history": new_steps[-5:],
                "last_guided_page_key": page_key,
                "last_second_candidate_id": None,
                "directive": GuideStepDirective(
                    snapshot_id=snap.snapshot_id,
                    step_id=f"live_{len(new_steps)}",
                    step_index=len(new_steps),
                    step_total=max(len(new_steps), 1),
                    target_id=backup.id,
                    speech_text=sp,
                    caption_text=f"Try tapping {lbl}",
                    plan_version=state.plan_version,
                ).model_dump(),
            }

    cache = get_live_agent_cache()
    cached = cache.get(
        snap.package,
        state.app_version,
        fingerprint,
        bucket,
        oem=oem,
        android_sdk=sdk,
        step_index=step_index,
    )
    if cached is not None:
        decision, err = validate_live_decision(cached.model_dump(), snap)
        if decision is not None:
            directive = _decision_to_directive(decision, snap, state)
            instr_lint = lint_speech_text(decision.instruction)
            step_note = f"{decision.action}:{decision.element_id or ''}:{instr_lint}"
            new_steps = [*state.steps_done, step_note]
            return {
                "phase": "done" if decision.action == "done" else "guiding",
                "live_agent_active": True,
                "steps_done": new_steps,
                "last_step_history": new_steps[-5:],
                "last_guided_page_key": page_key,
                "last_second_candidate_id": decision.second_candidate_id,
                "directive": directive,
            }

    page_knowledge: dict[str, Any] = {}
    with contextlib.suppress(Exception):
        async with get_session_factory()() as db:
            page_knowledge = await get_page_knowledge(
                db, package=snap.package, page_key=page_key
            )

    gemini_calls = state.gemini_calls
    hint = state.high_level_plan or None
    prompt1 = _build_live_prompt(
        goal=goal,
        language=state.prefs.language,
        snapshot=snap,
        steps_done=state.steps_done,
        high_level_plan=hint,
        page_knowledge=page_knowledge,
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
            page_knowledge=page_knowledge,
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
            "last_second_candidate_id": None,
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
            step_index=step_index,
            ttl_seconds=settings.live_agent_cache_ttl_seconds,
        )

    directive = _decision_to_directive(decision, snap, state)
    instr_lint = lint_speech_text(decision.instruction)
    step_note = f"{decision.action}:{decision.element_id or ''}:{instr_lint}"
    new_steps = [*state.steps_done, step_note]
    return {
        "gemini_calls": gemini_calls,
        "phase": "done" if decision.action == "done" else "guiding",
        "live_agent_active": True,
        "steps_done": new_steps,
        "last_step_history": new_steps[-5:],
        "last_guided_page_key": page_key,
        "last_second_candidate_id": decision.second_candidate_id,
        "directive": directive,
    }
