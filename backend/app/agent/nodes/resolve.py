"""Slow-path step resolution and snapshot validation (P8, 04 §4.2)."""
from __future__ import annotations

from typing import Any, Literal

from pydantic import BaseModel

from app.agent.prompts.system_v1 import SYSTEM_PROMPT_V1
from app.agent.schemas import (
    AskDirective,
    GuideStepDirective,
    Plan,
    ScreenSnapshot,
    ScrollHintDirective,
)
from app.agent.state import SessionState
from app.core.config import get_settings
from app.integrations.groq_client import call_groq_structured


class ResolveOutput(BaseModel):
    target_id: str | None = None
    reason: str = ""
    speech_text: str
    caption_text: str
    alt: Literal["scroll", "back", "ask"] | None = None


def validate_and_rewrite_resolution(
    res: ResolveOutput, snapshot: ScreenSnapshot
) -> ResolveOutput:
    """
    Anti-hallucination guard (04 §4.2, G5, J5):
    - target_id must exist in snapshot.elements, else reject (set target_id=None, alt="ask").
    - caption_text must contain the target element's label if it has one; else rewrite.
    """
    if res.target_id is None:
        return res

    elem_map = {el.id: el for el in snapshot.elements}
    target = elem_map.get(res.target_id)
    if target is None:
        # G5: reject hallucinated element ID — never reaches device
        return ResolveOutput(
            target_id=None,
            reason="rejected_unknown_target_id",
            speech_text="Adha screen-la kaanala. Konjam scroll pannunga.",
            caption_text="Control not found on screen. Please scroll or check.",
            alt="ask",
        )

    actual_label = (target.text or target.desc or "").strip()
    if actual_label and actual_label.lower() not in res.caption_text.lower():
        # J5: rewrite caption_text to include actual on-screen label
        res = res.model_copy(
            update={"caption_text": f"Tap {actual_label}"}
        )
    return res


async def resolve_node(state: SessionState) -> dict[str, Any]:
    """Resolve current step against snapshot using Groq (3 s timeout)."""
    if state.directive is not None or state.plan is None or state.snapshot is None:
        return {}

    plan = Plan.model_validate(state.plan)
    if state.current_step >= len(plan.steps):
        return {}

    step = plan.steps[state.current_step]
    snap = ScreenSnapshot.model_validate(state.snapshot)
    settings = get_settings()

    prompt = (
        f"Pick the exact element id from the snapshot for this step.\n"
        f"Step: {step.model_dump()}\n"
        f"Snapshot: {snap.model_dump()}\n"
        f"Return JSON: target_id, reason, speech_text, caption_text, alt (scroll|back|ask|null)."
    )

    raw = await call_groq_structured(
        prompt,
        ResolveOutput.model_json_schema(),
        timeout_seconds=settings.llm_resolve_timeout_seconds,
        tier="reasoning",
        reasoning_effort="medium",
        system_prefix=SYSTEM_PROMPT_V1,
        schema_name="resolve_output",
    )
    gemini_calls = state.gemini_calls + 1

    if raw is None:
        return {
            "gemini_calls": gemini_calls,
            "directive": AskDirective(
                speech_text="Indha screen-la adhu enga irukku-nu paaka mudiyala.",
                caption_text="I couldn't find that control on this screen.",
                chips=["Back", "Repeat"],
            ).model_dump(),
        }

    try:
        parsed = ResolveOutput.model_validate(raw)
    except Exception:
        return {
            "gemini_calls": gemini_calls,
            "directive": AskDirective(
                speech_text="Konjam scroll panni kaatunga.",
                caption_text="Please scroll a little and try again.",
                chips=["Back"],
            ).model_dump(),
        }

    validated = validate_and_rewrite_resolution(parsed, snap)

    if validated.target_id is None:
        if validated.alt == "scroll":
            return {
                "gemini_calls": gemini_calls,
                "directive": ScrollHintDirective(
                    direction="down",
                    speech_text=validated.speech_text,
                    caption_text=validated.caption_text,
                ).model_dump(),
            }
        return {
            "gemini_calls": gemini_calls,
            "directive": AskDirective(
                speech_text=validated.speech_text,
                caption_text=validated.caption_text,
                chips=["Back", "Stop"],
            ).model_dump(),
        }

    return {
        "gemini_calls": gemini_calls,
        "phase": "guiding",
        "directive": GuideStepDirective(
            snapshot_id=snap.snapshot_id,
            step_id=step.step_id,
            step_index=state.current_step + 1,
            step_total=len(plan.steps),
            target_id=validated.target_id,
            speech_text=validated.speech_text,
            caption_text=validated.caption_text,
            plan_version=plan.plan_version,
        ).model_dump(),
    }
