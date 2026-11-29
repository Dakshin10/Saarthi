"""Phase 11: Layer 3 Vision Fallback with numbered marks and zero screenshot persistence."""
from __future__ import annotations

import asyncio
import json
from typing import Any

from app.agent.nodes.live_agent import _decision_to_directive, validate_live_decision
from app.agent.nodes.respond import lint_speech_text
from app.agent.schemas import AskDirective, ScreenSnapshot
from app.agent.state import SessionState
from app.core.config import get_settings
from app.core.logging import get_logger

log = get_logger(__name__)


def is_tree_sparse(
    snapshot: ScreenSnapshot,
    min_labeled_clickables: int | None = None,
) -> bool:
    """Return True when the accessibility tree has too few labeled clickable elements."""
    threshold = (
        min_labeled_clickables
        if min_labeled_clickables is not None
        else get_settings().vision_min_labeled_clickables
    )
    labeled_clickables = sum(
        1
        for el in snapshot.elements
        if el.clickable and bool((el.text or el.desc or "").strip())
    )
    return labeled_clickables < threshold


async def call_vision_gemini(
    prompt: str,
    image_bytes: bytes,
    mark_to_element_id: dict[int, str],
    timeout_seconds: float | None = None,
) -> dict[str, Any] | None:
    """Call Gemini multimodal with a blurred, numbered screenshot and return LiveAgentDecision."""
    settings = get_settings()
    if not settings.gemini_api_key or not image_bytes:
        return None
    timeout = timeout_seconds or settings.gemini_resolve_timeout_seconds
    try:
        from google import genai
        from google.genai import types

        client = genai.Client(api_key=settings.gemini_api_key)

        def _invoke() -> dict[str, Any] | None:
            resp = client.models.generate_content(
                model=settings.gemini_model,
                contents=types.Content(
                    parts=[
                        types.Part.from_text(text=prompt),
                        types.Part.from_bytes(data=image_bytes, mime_type="image/jpeg"),
                    ]
                ),
                config=types.GenerateContentConfig(
                    response_mime_type="application/json",
                    temperature=0.1,
                ),
            )
            raw_text = (getattr(resp, "text", None) or "").strip()
            if not raw_text:
                return None
            parsed = json.loads(raw_text)
            if isinstance(parsed, dict) and "mark_number" in parsed and "element_id" not in parsed:
                mark = parsed.pop("mark_number")
                if isinstance(mark, int) and mark in mark_to_element_id:
                    parsed["element_id"] = mark_to_element_id[mark]
            return parsed if isinstance(parsed, dict) else None

        return await asyncio.wait_for(asyncio.to_thread(_invoke), timeout=timeout)
    except Exception as exc:
        log.warning("vision_fallback_call_failed", error=type(exc).__name__)
        return None


async def vision_fallback_node(
    state: SessionState,
    *,
    image_bytes: bytes | None = None,
    mark_to_element_id: dict[int, str] | None = None,
) -> dict[str, Any]:
    """
    Layer 3 Vision Fallback:
    - Requires opt-in state.prefs.visual_fallback == True.
    - Picks a numbered box -> grounded element_id via LiveAgentDecision contract.
    - Screenshot bytes are discarded immediately and never stored in state or traces.
    """
    if not state.prefs.visual_fallback:
        return {
            "directive": AskDirective(
                speech_text="Visual guide off-la irukku. Settings-la on pannunga.",
                caption_text="Visual fallback is off. Please enable it in Settings.",
                chips=["Repeat", "Stop"],
            ).model_dump()
        }

    img = image_bytes if image_bytes is not None else state.visual_image_bytes
    if state.snapshot is None or not img:
        return {"visual_image_bytes": None}

    snap = ScreenSnapshot.model_validate(state.snapshot)
    goal = (state.goal or state.transcript or "").strip()
    marks = mark_to_element_id or {
        idx: el.id for idx, el in enumerate(snap.elements, start=1) if el.clickable
    }
    prompt = (
        "You are Saarthi's visual screen guide. Pick ONE numbered box to tap next.\n"
        f"Goal: {goal}\n"
        f"Language: {state.prefs.language}\n"
        f"Available marks: {json.dumps(marks)}\n"
        "Return JSON with action, mark_number or element_id, instruction (<=15 words), confidence."
    )

    try:
        raw = await call_vision_gemini(prompt, img, marks)
    finally:
        # Never persist or forward screenshot bytes
        img = b""
        image_bytes = b""

    if isinstance(raw, dict) and "mark_number" in raw and "element_id" not in raw:
        m = raw.pop("mark_number")
        if isinstance(m, int) and m in marks:
            raw["element_id"] = marks[m]

    decision, _err = validate_live_decision(raw, snap)
    if decision is None:
        return {
            "visual_image_bytes": None,
            "gemini_calls": state.gemini_calls + 1,
            "directive": AskDirective(
                speech_text="Screen theliva theriyala. Konjam sollunga.",
                caption_text="I couldn't read the screen clearly. Which button should we tap?",
                chips=["Repeat", "Stop"],
            ).model_dump(),
        }

    directive = _decision_to_directive(decision, snap, state)
    instr_lint = lint_speech_text(decision.instruction)
    step_note = f"vision:{decision.action}:{decision.element_id or ''}:{instr_lint}"
    return {
        "visual_image_bytes": None,
        "gemini_calls": state.gemini_calls + 1,
        "phase": "done" if decision.action == "done" else "guiding",
        "live_agent_active": True,
        "steps_done": [*state.steps_done, step_note],
        "directive": directive,
    }
