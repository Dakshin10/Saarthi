"""Plan generation and intent-confirmation nodes (P6)."""
from __future__ import annotations

import uuid
from typing import Any

from app.agent.prompts.system_v1 import SYSTEM_PROMPT_V1
from app.agent.schemas import (
    AskDirective,
    ConfirmIntentDirective,
    GuideStepDirective,
    Plan,
    ProposeActionDirective,
    SpeakDirective,
)
from app.agent.state import SessionState
from app.integrations.gemini import call_gemini_structured
from app.recipes.loader import find_recipe


def _app_to_package(app: str | None) -> str | None:
    if not app:
        return None
    lower = app.lower()
    if "whatsapp" in lower or lower == "wa":
        return "com.whatsapp"
    if "setting" in lower:
        return "com.android.settings"
    if "chrome" in lower:
        return "com.android.chrome"
    return None


async def plan_node(state: SessionState) -> dict[str, Any]:
    """
    Generate a validated Plan using matching recipe as prior + Gemini structured output.
    """
    if state.directive is not None:
        return {}

    app_pkg = _app_to_package(state.app)
    keywords = (state.transcript or "").split() + ([state.goal] if state.goal else [])
    recipe = find_recipe(keywords, app_package=app_pkg)

    prompt = (
        f"{SYSTEM_PROMPT_V1}\n\n"
        f"Create a step-by-step Plan JSON for the user's task.\n"
        f"Goal: {state.goal or state.transcript}\n"
        f"App package: {app_pkg or 'unknown'}\n"
        f"Current screen snapshot: {state.snapshot}\n"
        f"Recipe prior (if any, live screen wins): {recipe}\n"
        f"Return valid Plan JSON."
    )

    raw = await call_gemini_structured(prompt, Plan.model_json_schema())
    gemini_calls = state.gemini_calls + 1

    if raw is None:
        # Timeout / invalid JSON fallback (H3/H4) — preserve state
        return {
            "gemini_calls": gemini_calls,
            "directive": SpeakDirective(
                speech_text=(
                    "Mannikkavum, ippo plan panna mudiyala. "
                    "Konjam kalichu muyarchi pannunga."
                ),
                caption_text="Sorry, I couldn't plan that right now. Please try again.",
            ).model_dump(),
        }

    try:
        plan = Plan.model_validate(raw)
        if not plan.plan_id:
            plan.plan_id = f"plan_{uuid.uuid4().hex[:12]}"
    except Exception:
        return {
            "gemini_calls": gemini_calls,
            "directive": AskDirective(
                speech_text="Idha sariya purinjikala. Konjam theliva sollunga.",
                caption_text="I didn't quite catch that. Could you rephrase?",
                chips=["WhatsApp Font", "Phone Settings"],
            ).model_dump(),
        }

    return {
        "plan": plan.model_dump(),
        "plan_version": plan.plan_version,
        "current_step": 0,
        "gemini_calls": gemini_calls,
    }


async def confirm_node(state: SessionState) -> dict[str, Any]:
    """
    Emit CONFIRM_INTENT for tasks with >= 2 steps when echo_enabled=True.
    Skip echo for single-step tasks or when echo_enabled=False.
    """
    if state.directive is not None or state.plan is None:
        return {}

    plan = Plan.model_validate(state.plan)
    should_echo = state.prefs.echo_enabled and len(plan.steps) >= 2

    if should_echo:
        # Intent echo <= 10 words
        echo_speech = f"{state.app or 'Idha'} maathanum, sariya?"
        echo_caption = f"{plan.goal} — right?"
        return {
            "phase": "confirming",
            "directive": ConfirmIntentDirective(
                speech_text=echo_speech,
                caption_text=echo_caption,
                chips=["Aama", "Illa"],
            ).model_dump(),
        }

    # Skip echo -> guide first step immediately
    step = plan.steps[0]
    if step.assist and step.assist.type == "OPEN_APP":
        return {
            "phase": "guiding",
            "directive": ProposeActionDirective(
                action_type="OPEN_APP",
                package=step.assist.package,
                speech_text=step.speech_text,
                caption_text=step.caption_text,
            ).model_dump(),
        }

    snap_id = (state.snapshot or {}).get("snapshot_id", "snap_0")
    return {
        "phase": "guiding",
        "directive": GuideStepDirective(
            snapshot_id=snap_id,
            step_id=step.step_id,
            step_index=1,
            step_total=len(plan.steps),
            target_id=None,
            speech_text=step.speech_text,
            caption_text=step.caption_text,
            plan_version=plan.plan_version,
        ).model_dump(),
    }
