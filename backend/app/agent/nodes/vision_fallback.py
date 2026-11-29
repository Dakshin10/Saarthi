"""Phase 11: Layer 3 Vision Fallback with numbered marks and zero screenshot persistence."""
from __future__ import annotations

import json
from typing import Any

from app.agent.nodes.live_agent import _decision_to_directive, validate_live_decision
from app.agent.nodes.respond import lint_speech_text
from app.agent.schemas import AskDirective, ScreenSnapshot
from app.agent.state import SessionState
from app.core.config import get_settings
from app.core.logging import get_logger
from app.integrations.groq_client import call_vision_groq as _groq_vision_call
from app.llm.factory import get_llm_client
from app.llm.groq import has_usable_groq_key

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


async def call_vision_groq(
    prompt: str,
    image_bytes: bytes,
    mark_to_element_id: dict[int, str],
    timeout_seconds: float | None = None,
) -> dict[str, Any] | None:
    """Call Groq multimodal vision with a blurred, numbered screenshot."""
    return await _groq_vision_call(
        prompt, image_bytes, mark_to_element_id, timeout_seconds=timeout_seconds
    )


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

    if (
        has_usable_groq_key(get_settings().groq_api_key)
        and not get_llm_client().health_state().vision_enabled
    ):
        return {
            "visual_image_bytes": None,
            "directive": AskDirective(
                speech_text="Visual guide ippo available illa. Konjam sollunga.",
                caption_text=(
                    "Visual fallback model is unavailable right now. Which button should we tap?"
                ),
                chips=["Repeat", "Stop"],
            ).model_dump(),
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
        raw = await call_vision_groq(prompt, img, marks)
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
