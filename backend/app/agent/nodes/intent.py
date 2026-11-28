"""Intent classification, clarify, and answer nodes (P6)."""
from __future__ import annotations

from typing import Any, Literal

from pydantic import BaseModel, Field

from app.agent.prompts.system_v1 import SYSTEM_PROMPT_V1
from app.agent.schemas import AskDirective, SpeakDirective
from app.agent.state import SessionState
from app.integrations.gemini import call_gemini_structured
from app.safety.policy import is_refused_intent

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

    prompt = (
        f"{SYSTEM_PROMPT_V1}\n\n"
        f"Classify this user utterance and extract app and goal.\n"
        f"Utterance: {transcript}\n"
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
