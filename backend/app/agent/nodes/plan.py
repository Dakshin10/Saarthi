"""Plan generation and intent-confirmation nodes (P6)."""
from __future__ import annotations

import uuid
from typing import Any

from app.agent.nodes.grounded_plan import (
    build_grounded_confirm_chips,
    build_grounded_confirm_speech,
    fetch_grounded_high_level_plan,
)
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
from app.core.config import get_settings
from app.db.database import get_session_factory
from app.integrations.gemini import call_gemini_structured
from app.nav.planner import plan_from_nav_kb
from app.recipes.loader import find_recipe


def _app_to_package(app: str | None) -> str | None:
    if not app:
        return None
    lower = app.lower()
    if "whatsapp" in lower or lower == "wa":
        return "com.whatsapp"
    if "setting" in lower:
        return "com.android.settings"
    if "chrome" in lower or "browser" in lower:
        return "com.android.chrome"
    if "youtube" in lower:
        return "com.google.android.youtube"
    if "gmail" in lower or "mail" in lower or "email" in lower:
        return "com.google.android.gm"
    if "map" in lower:
        return "com.google.android.apps.maps"
    if "camera" in lower:
        return "com.android.camera2"
    if "photo" in lower or "gallery" in lower:
        return "com.google.android.apps.photos"
    if "phone" in lower or "dialer" in lower or "call" in lower:
        return "com.google.android.dialer"
    if "message" in lower or "sms" in lower:
        return "com.google.android.apps.messaging"
    if "clock" in lower or "alarm" in lower or "timer" in lower:
        return "com.google.android.deskclock"
    if "calendar" in lower:
        return "com.google.android.calendar"
    if "play store" in lower or "playstore" in lower:
        return "com.android.vending"
    return None


async def plan_node(state: SessionState) -> dict[str, Any]:
    """
    Generate a validated Plan using Navigation KB fast path, else recipe prior + Gemini.
    """
    if state.directive is not None:
        return {}

    app_pkg = _app_to_package(state.app)
    snap = state.snapshot or {}
    raw_transcript = (state.transcript or "").strip()
    raw_goal = state.goal.replace("_", " ").strip() if state.goal else ""
    query_candidates = [q for q in dict.fromkeys([raw_transcript, raw_goal]) if q]

    kb_result = None
    settings = get_settings()
    if query_candidates:
        try:
            async with get_session_factory()() as db:
                for q_text in query_candidates:
                    kb_result = await plan_from_nav_kb(
                        db,
                        query=q_text,
                        app_package=app_pkg,
                        from_signature=snap.get("screen_signature"),
                        current_package=snap.get("package"),
                        language=state.prefs.language,
                        oem=state.oem,
                        min_score=settings.live_agent_kb_threshold,
                    )
                    if kb_result is not None:
                        break
        except Exception:
            kb_result = None

    if kb_result is not None:
        kb_plan, kb_dest = kb_result
        return {
            "plan": kb_plan.model_dump(),
            "plan_version": kb_plan.plan_version,
            "plan_ahead": True,
            "current_step": 0,
            "nav_destination_id": kb_dest.id,
            "gemini_calls": state.gemini_calls,
        }

    keywords = (state.transcript or "").split() + ([state.goal] if state.goal else [])
    recipe = find_recipe(keywords, app_package=app_pkg)
    if recipe is None:
        grounded_steps = list(state.high_level_plan)
        grounded_urls = list(state.grounding_source_urls)
        gemini_calls = state.gemini_calls
        if not grounded_steps:
            goal_text = (state.goal or state.transcript or "").strip()
            grounded_steps, grounded_urls = await fetch_grounded_high_level_plan(
                goal_text,
                state.app,
                state.prefs.language,
            )
            if grounded_steps or grounded_urls:
                gemini_calls += 1

        if state.snapshot is not None:
            return {
                "live_agent_active": True,
                "plan": None,
                "high_level_plan": grounded_steps,
                "grounding_source_urls": grounded_urls,
                "gemini_calls": gemini_calls,
            }

        if grounded_steps:
            goal_text = (state.goal or state.transcript or "Task").strip()
            speech_txt, cap_txt = build_grounded_confirm_speech(
                goal_text, len(grounded_steps), state.prefs.language
            )
            return {
                "phase": "confirming",
                "live_agent_active": True,
                "plan": None,
                "high_level_plan": grounded_steps,
                "grounding_source_urls": grounded_urls,
                "gemini_calls": gemini_calls,
                "directive": ConfirmIntentDirective(
                    speech_text=speech_txt,
                    caption_text=cap_txt,
                    chips=build_grounded_confirm_chips(state.prefs.language),
                ).model_dump(),
            }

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
        # Intent echo <= 15 words, single active language
        lang = state.prefs.language
        goal_short = " ".join(plan.goal.split()[:8])
        if lang == "en":
            echo_speech = f"{goal_short} — right?"
            echo_caption = f"{plan.goal} — right?"
            chips = ["Yes", "No"]
        elif lang == "ta":
            echo_speech = f"{goal_short} — சரியா?"
            echo_caption = f"{plan.goal} — சரியா?"
            chips = ["ஆம்", "இல்லை"]
        elif lang == "hi":
            echo_speech = f"{goal_short} — सही है?"
            echo_caption = f"{plan.goal} — सही है?"
            chips = ["हाँ", "नहीं"]
        else:
            echo_speech = f"{state.app or 'Idha'} maathanum, sariya?"
            echo_caption = f"{plan.goal} — right?"
            chips = ["Aama", "Illa"]
        return {
            "phase": "confirming",
            "directive": ConfirmIntentDirective(
                speech_text=echo_speech,
                caption_text=echo_caption,
                chips=chips,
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
