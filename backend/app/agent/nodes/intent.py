"""Intent classification, clarify, and answer nodes (P6)."""
from __future__ import annotations

from typing import Any, Literal

from pydantic import BaseModel, Field

from app.agent.normalizer import get_transcript_normalizer
from app.agent.prompts.messages import get_message
from app.agent.prompts.system_v1 import SYSTEM_PROMPT_V1
from app.agent.schemas import AskDirective, EndDirective, GuideStepDirective, Plan, SpeakDirective
from app.agent.state import SessionState
from app.integrations.gemini import call_gemini_structured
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
                chips=["WhatsApp Font", "Explain screen"],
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

    # Fast path for local/cloud quick replies (yes/no/repeat/stop) — skip Gemini LLM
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
    prompt = (
        f"{SYSTEM_PROMPT_V1}\n\n"
        f"Classify this user utterance and extract app and goal.\n"
        f"Code-mixed examples:\n"
        f"- 'WhatsApp-la font size perusa maathanum' -> "
        f"task, app='WhatsApp', goal='increase font size'\n"
        f"- 'YouTube video speed kam karna hai' -> "
        f"task, app='YouTube', goal='reduce playback speed'\n"
        f"- 'Phone-la alarm podanum' -> task, app='Clock', goal='set alarm'\n"
        f"Utterance: {transcript}\n"
        f"Normalized gloss: {norm.english_gloss}\n"
        f"Current package: {(state.snapshot or {}).get('package', 'unknown')}\n"
        f"Return JSON with keys: intent_class, app, goal, ambiguous_app, chips, "
        f"answer_speech, answer_caption."
    )

    raw = await call_gemini_structured(
        prompt, IntentResult.model_json_schema()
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
        # Timeout / invalid JSON fallback (H3 / H4) — preserve state, return safe ASK/SPEAK
        return {
            "intent_class": "clarify",
            "gemini_calls": gemini_calls,
            "directive": AskDirective(
                speech_text="Mannikkavum, konjam neram kalichu thirumba sollunga.",
                caption_text="Sorry, please say that again.",
                chips=["WhatsApp Font", "Wi-Fi", "Text Size"],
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
                chips=["WhatsApp", "Phone Settings"],
            ).model_dump(),
        }

    if parsed.ambiguous_app or (parsed.intent_class == "task" and not parsed.app):
        # J7: one clarifying question with chips
        return {
            "intent_class": "task",
            "app": None,
            "goal": parsed.goal,
            "gemini_calls": gemini_calls,
            "directive": AskDirective(
                speech_text="Endha app-la idha pannanum?",
                caption_text="Which app should I help you with?",
                chips=parsed.chips or ["WhatsApp", "Phone Settings"],
            ).model_dump(),
        }

    return {
        "intent_class": parsed.intent_class,
        "app": parsed.app,
        "goal": parsed.goal,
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
            chips=["WhatsApp", "Phone Settings"],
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
    return {
        "directive": SpeakDirective(
            speech_text="Idhu ungal screen. Enna udhavi venum sollunga.",
            caption_text="This is your current screen. Tell me what you'd like to do.",
        ).model_dump()
    }
