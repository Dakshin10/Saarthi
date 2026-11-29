"""Intent classification, clarify, and answer nodes (P6)."""
from __future__ import annotations

import re
from typing import Any, Literal

from pydantic import BaseModel, Field

from app.agent.nodes.plan import _has_system_setting_keyword
from app.agent.normalizer import get_transcript_normalizer
from app.agent.prompts.messages import get_message
from app.agent.prompts.system_v1 import SYSTEM_PROMPT_V1
from app.agent.schemas import AskDirective, EndDirective, GuideStepDirective, Plan, SpeakDirective
from app.agent.state import SessionState
from app.core.config import get_settings
from app.integrations.groq_client import call_groq_structured
from app.safety.policy import is_refused_intent

_QUICK_REPLY_MAP: dict[str, tuple[str, ...]] = {
    "YES": ("yes", "aama", "aam", "haan", "ha", "seri", "ok", "ஆம்", "ஆமா", "हाँ", "हां", "சரி"),
    "NO": (
        "no",
        "illa",
        "illai",
        "nahin",
        "nahi",
        "na",
        "vendaam",
        "இல்லை",
        "வேண்டாம்",
        "नहीं",
    ),
    "REPEAT": ("repeat", "again", "meendum", "phir se", "dobara", "மீண்டும்", "दोबारा", "फिर से"),
    "STOP": ("stop", "cancel", "niruttu", "ruko", "band karo", "நிறுத்து", "रोको", "बंद करो"),
}


def match_quick_reply(transcript: str) -> str | None:
    """Fast deterministic parser for yes/no/repeat/stop quick replies (skips LLM)."""
    cleaned = transcript.strip().lower().rstrip(".,!?।")
    if not cleaned:
        return None
    words = cleaned.split()
    if len(words) > 4:
        return None
    for command, phrases in _QUICK_REPLY_MAP.items():
        if cleaned in phrases:
            return command
    return None

IntentClass = Literal[
    "task",
    "explain_screen",
    "how_to_question",
    "chitchat",
    "unsupported_sensitive",
    "out_of_scope",
]


class IntentResult(BaseModel):
    intent_class: IntentClass
    app: str | None = None
    goal: str | None = None
    ambiguous_app: bool = False
    chips: list[str] = Field(default_factory=list)
    answer_speech: str | None = None
    answer_caption: str | None = None


def _match_installed_app_label(
    transcript: str, device_apps: list[dict[str, str]]
) -> str | None:
    lower = transcript.lower()
    for item in sorted(
        device_apps, key=lambda x: len(str(x.get("label", ""))), reverse=True
    ):
        lbl = str(item.get("label", "")).strip()
        if len(lbl) < 2:
            continue
        if re.search(rf"(^|[^\w]){re.escape(lbl.lower())}([^\w]|$)", lower):
            return lbl
    return None


def _default_app_chips(device_apps: list[dict[str, str]]) -> list[str]:
    labels = [
        str(a.get("label", "")).strip()
        for a in device_apps
        if str(a.get("label", "")).strip()
    ]
    if labels:
        return labels[:3]
    return ["Settings", "Search apps"]


def _heuristic_intent_fallback(transcript: str) -> IntentResult | None:
    """Fast deterministic fallback for obvious ambiguous/refused cases when needed."""
    lower = transcript.lower()
    if is_refused_intent(lower):
        return IntentResult(
            intent_class="unsupported_sensitive",
            goal=transcript,
        )
    # Ambiguous font/text size without app name (J7)
    has_font = any(
        w in lower
        for w in ["font", "ezhuthu", "text size", "perusa", "எழுத்து"]
    )
    has_app = any(
        a in lower
        for a in ["whatsapp", "wa", "settings", "phone settings", "chrome"]
    )
    if has_font and not has_app:
        return IntentResult(
            intent_class="task",
            app=None,
            goal="increase_font_size",
            ambiguous_app=True,
            chips=["WhatsApp", "Phone Settings"],
        )
    return None


async def intent_node(state: SessionState) -> dict[str, Any]:
    """
    Classify user utterance into one of the 6 intent classes.
    Ignores detected_language (A11) — routes strictly on text + snapshot.
    """
    transcript = (state.transcript or "").strip()
    if not transcript:
        return {
            "intent_class": "chitchat",
            "directive": AskDirective(
                speech_text="Enna udhavi venum? Thirumba sollunga.",
                caption_text="What help do you need? Please say again.",
                chips=_default_app_chips(state.device_apps),
            ).model_dump(),
        }

    # Check refused intents immediately
    if is_refused_intent(transcript):
        return {
            "intent_class": "unsupported_sensitive",
            "goal": transcript,
            "directive": SpeakDirective(
                speech_text=(
                    "Mannikkavum, panam anuppuvadhu alladhu OTP "
                    "pagirvadhu naan seiya maatten."
                ),
                caption_text="Sorry, I cannot help with sending money or sharing OTPs.",
            ).model_dump(),
        }

    # Fast path for local/cloud quick replies (yes/no/repeat/stop) — skip LLM
    quick_cmd = match_quick_reply(transcript)
    if quick_cmd is not None:
        lang = state.prefs.language
        if quick_cmd == "STOP":
            msg = get_message("stop", lang)
            return {
                "intent_class": "chitchat",
                "control_command": "STOP",
                "phase": "done",
                "directive": EndDirective(
                    speech_text=msg["speech"],
                    caption_text=msg["caption"],
                ).model_dump(),
            }
        if quick_cmd == "REPEAT":
            if state.directive is not None:
                return {"control_command": "REPEAT", "directive": state.directive}
            msg = get_message("repeat_fallback", lang)
            return {
                "intent_class": "chitchat",
                "control_command": "REPEAT",
                "directive": SpeakDirective(
                    speech_text=msg["speech"],
                    caption_text=msg["caption"],
                ).model_dump(),
            }
        if quick_cmd == "YES":
            if state.plan is not None:
                plan = Plan.model_validate(state.plan)
                idx = min(state.current_step, len(plan.steps) - 1)
                step = plan.steps[idx]
                return {
                    "intent_class": "task",
                    "control_command": "YES",
                    "phase": "guiding",
                    "directive": GuideStepDirective(
                        snapshot_id=(state.snapshot or {}).get("snapshot_id", "snap_0"),
                        step_id=step.step_id,
                        step_index=idx + 1,
                        step_total=len(plan.steps),
                        target_id=None,
                        speech_text=step.speech_text,
                        caption_text=step.caption_text,
                        plan_version=plan.plan_version,
                    ).model_dump(),
                }
            msg = get_message("yes_ack", lang)
            return {
                "intent_class": "chitchat",
                "control_command": "YES",
                "directive": SpeakDirective(
                    speech_text=msg["speech"],
                    caption_text=msg["caption"],
                ).model_dump(),
            }
        if quick_cmd == "NO":
            msg = get_message("no_ack", lang)
            return {
                "intent_class": "clarify",
                "control_command": "NO",
                "phase": "idle",
                "plan": None,
                "directive": AskDirective(
                    speech_text=msg["speech"],
                    caption_text=msg["caption"],
                    chips=["WhatsApp Font", "Phone Settings"],
                ).model_dump(),
            }

    norm = get_transcript_normalizer().normalize(transcript, state.prefs.language)
    installed_summary = ", ".join(
        str(a.get("label", "")).strip()
        for a in state.device_apps[:25]
        if str(a.get("label", "")).strip()
    )
    apps_block = f"Installed apps on phone: {installed_summary}\n" if installed_summary else ""
    system_prefix = (
        f"{SYSTEM_PROMPT_V1}\n\n"
        "Classify the user utterance and extract app and goal.\n"
        "- Respond in the user's selected `User language` (if `en`, keep English; "
        "do NOT reply in Tamil or Hindi when `User language` is `en`).\n"
        "- Actionable questions phrased like 'how to <do X> in <app>' or "
        "'how do I <do X> on <app>' are `intent_class='task'` with `app` and `goal`, "
        "NOT `how_to_question`.\n"
        "- Pick `app` matching an installed app on the phone when applicable.\n"
        "- For phone/OS settings (Bluetooth, Wi-Fi, brightness, dark mode, battery, "
        "volume, storage, accessibility, date/time), set intent_class='task', "
        "app='Settings', ambiguous_app=false.\n"
        "- For `how_to_question`, `explain_screen`, or `chitchat`, populate "
        "`answer_speech` and `answer_caption` in `User language`.\n"
        "Code-mixed examples:\n"
        "- 'WhatsApp-la font size perusa maathanum' -> "
        "task, app='WhatsApp', goal='increase font size'\n"
        "- 'YouTube video speed kam karna hai' -> "
        "task, app='YouTube', goal='reduce playback speed'\n"
        "- 'Phone-la alarm podanum' -> task, app='Clock', goal='set alarm'\n"
        "- 'how to chat to my friend in instagram' -> "
        "task, app='Instagram', goal='chat with a friend'\n"
        "Return JSON with keys: intent_class, app, goal, ambiguous_app, chips, "
        "answer_speech, answer_caption."
    )
    prompt = (
        f"{apps_block}"
        f"User language: {state.prefs.language}\n"
        f"Utterance: {transcript}\n"
        f"Normalized gloss: {norm.english_gloss}\n"
        f"Current package: {(state.snapshot or {}).get('package', 'unknown')}"
    )

    settings = get_settings()
    raw = await call_groq_structured(
        prompt,
        IntentResult.model_json_schema(),
        timeout_seconds=settings.llm_intent_timeout_seconds,
        tier="fast",
        reasoning_effort="low",
        system_prefix=system_prefix,
        schema_name="intent_result",
    )
    gemini_calls = state.gemini_calls + 1

    if raw is None:
        # Check heuristic for J7 / safe fallback (H3/H4)
        heur = _heuristic_intent_fallback(transcript)
        if heur is not None:
            return {
                "intent_class": heur.intent_class,
                "app": heur.app,
                "goal": heur.goal,
                "gemini_calls": gemini_calls,
                "directive": AskDirective(
                    speech_text="Endha app-la ezhuthu perusa pannanum?",
                    caption_text="Which app should I make text bigger in?",
                    chips=heur.chips or ["WhatsApp", "Phone Settings"],
                ).model_dump()
                if heur.ambiguous_app
                else None,
            }
        matched_app = _match_installed_app_label(transcript, state.device_apps)
        if matched_app is not None or _has_system_setting_keyword(transcript):
            return {
                "intent_class": "task",
                "app": matched_app or "Settings",
                "goal": transcript,
                "gemini_calls": gemini_calls,
                "turns": [*state.turns[-5:], {"role": "user", "text": transcript}],
            }
        # Timeout / invalid JSON fallback (H3 / H4) — preserve state, return safe ASK/SPEAK
        return {
            "intent_class": "clarify",
            "gemini_calls": gemini_calls,
            "directive": AskDirective(
                speech_text="Mannikkavum, konjam neram kalichu thirumba sollunga.",
                caption_text="Sorry, please say that again.",
                chips=_default_app_chips(state.device_apps),
            ).model_dump(),
        }

    try:
        parsed = IntentResult.model_validate(raw)
    except Exception:
        return {
            "intent_class": "clarify",
            "gemini_calls": gemini_calls,
            "directive": AskDirective(
                speech_text="Endha app-la udhavi venum?",
                caption_text="Which app do you need help with?",
                chips=_default_app_chips(state.device_apps),
            ).model_dump(),
        }

    resolved_app = parsed.app
    if not resolved_app and not parsed.ambiguous_app and parsed.intent_class == "task":
        matched_app = _match_installed_app_label(transcript, state.device_apps)
        if matched_app is not None:
            resolved_app = matched_app
        elif _has_system_setting_keyword(transcript):
            resolved_app = "Settings"

    if parsed.ambiguous_app or (parsed.intent_class == "task" and not resolved_app):
        # J7: one clarifying question with chips
        return {
            "intent_class": "task",
            "app": None,
            "goal": parsed.goal,
            "gemini_calls": gemini_calls,
            "directive": AskDirective(
                speech_text="Endha app-la idha pannanum?",
                caption_text="Which app should I help you with?",
                chips=parsed.chips or _default_app_chips(state.device_apps),
            ).model_dump(),
        }

    return {
        "intent_class": parsed.intent_class,
        "app": resolved_app,
        "goal": parsed.goal,
        "answer_speech": parsed.answer_speech,
        "answer_caption": parsed.answer_caption,
        "gemini_calls": gemini_calls,
        "turns": [*state.turns[-5:], {"role": "user", "text": transcript}],
    }


async def clarify_node(state: SessionState) -> dict[str, Any]:
    if state.directive is not None:
        return {}
    return {
        "directive": AskDirective(
            speech_text="Endha app-la udhavi venum?",
            caption_text="Which app do you need help with?",
            chips=_default_app_chips(state.device_apps),
        ).model_dump()
    }


async def answer_node(state: SessionState) -> dict[str, Any]:
    if state.directive is not None:
        return {}
    if state.intent_class == "unsupported_sensitive":
        return {
            "directive": SpeakDirective(
                speech_text="Idhu sensitive vishayam. Naan idhukku udhava maatten.",
                caption_text="I cannot assist with payments or OTPs.",
            ).model_dump()
        }
    if state.answer_caption or state.answer_speech:
        cap = (state.answer_caption or state.answer_speech or "").strip()
        sp = (state.answer_speech or state.answer_caption or "").strip()
        return {
            "directive": SpeakDirective(
                speech_text=sp or cap,
                caption_text=cap or sp,
            ).model_dump()
        }
    return {
        "directive": SpeakDirective(
            speech_text="Idhu ungal screen. Enna udhavi venum sollunga.",
            caption_text="This is your current screen. Tell me what you'd like to do.",
        ).model_dump()
    }
