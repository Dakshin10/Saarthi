"""Intent classification, clarify, and answer nodes (P6)."""
from __future__ import annotations

import re
from typing import Any, Literal

from pydantic import BaseModel, Field

from app.agent.intent_fidelity import (
    is_bare_or_unclear_utterance,
    is_chitchat_utterance,
    is_question_utterance,
    is_unsupported_action,
    resolve_literal_package,
    strip_leading_correction,
)
from app.agent.nodes.plan import _app_to_package, _has_system_setting_keyword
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
    "SHOW_AGAIN": (
        "show me again",
        "show again",
        "highlight again",
        "show target",
        "replay",
        "meendum kaattu",
        "phir se dikhao",
        "दोबारा दिखाओ",
        "फिर से दिखाओ",
        "மீண்டும் காட்டு",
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


_PKG_FRIENDLY_NAMES: dict[str, str] = {
    "com.whatsapp.w4b": "WhatsApp Business",
    "com.whatsapp": "WhatsApp",
    "com.google.android.apps.youtube.music": "YouTube Music",
    "com.instagram.android": "Instagram",
    "com.instagram.barcelona": "Threads",
    "com.spotify.music": "Spotify",
    "org.telegram.messenger": "Telegram",
    "com.flipkart.android": "Flipkart",
    "in.amazon.mShop.android.shopping": "Amazon",
    "in.swiggy.android": "Swiggy",
    "com.application.zomato": "Zomato",
    "com.ubercab": "Uber",
    "com.rapido.passenger": "Rapido",
    "com.linkedin.android": "LinkedIn",
    "com.discord": "Discord",
    "com.reddit.frontpage": "Reddit",
    "notion.id": "Notion",
    "com.twitter.android": "X",
    "com.android.settings": "Settings",
    "com.android.chrome": "Chrome",
    "com.google.android.youtube": "YouTube",
    "com.google.android.gm": "Gmail",
    "com.google.android.apps.maps": "Maps",
    "com.android.camera2": "Camera",
    "com.google.android.apps.photos": "Photos",
    "com.google.android.dialer": "Phone",
    "com.google.android.apps.messaging": "Messages",
    "com.google.android.deskclock": "Clock",
    "com.sec.android.app.clockpackage": "Clock",
    "com.sec.android.app.camera": "Camera",
    "com.sec.android.gallery3d": "Gallery",
    "com.google.android.calculator": "Calculator",
    "com.sec.android.app.popupcalculator": "Calculator",
    "com.google.android.apps.nbu.files": "Files",
    "com.sec.android.app.myfiles": "My Files",
    "com.google.android.contacts": "Contacts",
    "com.samsung.android.app.contacts": "Contacts",
    "com.google.android.calendar": "Calendar",
    "com.android.vending": "Play Store",
}

_CATEGORY_DISAMBIGUATION_RULES: tuple[tuple[tuple[str, ...], list[str]], ...] = (
    (
        (
            "book a cab",
            "book a taxi",
            "book cab",
            "book taxi",
            "book a ride",
            "book ride",
            "book an auto",
        ),
        ["Uber", "Rapido", "Ola"],
    ),
    (
        (
            "order food",
            "buy food",
            "food delivery",
            "order dinner",
            "order lunch",
            "order breakfast",
        ),
        ["Swiggy", "Zomato"],
    ),
    (
        ("shop online", "buy online", "order online"),
        ["Amazon", "Flipkart", "Meesho", "Myntra"],
    ),
)


def _resolve_category_apps(
    transcript: str, device_apps: list[dict[str, str]]
) -> list[str]:
    lower = transcript.strip().lower()
    if not lower:
        return []
    installed_by_lower = {
        str(a.get("label", "")).strip().lower(): str(a.get("label", "")).strip()
        for a in device_apps
        if str(a.get("label", "")).strip()
    }
    for triggers, candidate_labels in _CATEGORY_DISAMBIGUATION_RULES:
        if any(
            re.search(rf"(^|[^a-z0-9]){re.escape(trig)}([^a-z0-9]|$)", lower)
            for trig in triggers
        ):
            matches = [
                installed_by_lower[c.lower()]
                for c in candidate_labels
                if c.lower() in installed_by_lower
            ]
            return matches
    return []


def _infer_known_app_name(transcript: str) -> str | None:
    pkg = resolve_literal_package(transcript) or _app_to_package(transcript)
    if pkg is None:
        return None
    return _PKG_FRIENDLY_NAMES.get(pkg)


def _format_installed_apps(
    transcript: str,
    device_apps: list[dict[str, str]],
    limit: int = 150,
) -> str:
    matched = _match_installed_app_label(transcript, device_apps)
    labels: list[str] = []
    seen: set[str] = set()
    if matched:
        labels.append(matched)
        seen.add(matched.lower())
    for a in device_apps:
        lbl = str(a.get("label", "")).strip()
        if not lbl:
            continue
        key = lbl.lower()
        if key in seen:
            continue
        seen.add(key)
        labels.append(lbl)
        if len(labels) >= limit:
            break
    return ", ".join(labels)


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


def _names_an_app_or_setting(
    transcript: str, llm_app: str | None, prematched_app: str | None
) -> bool:
    """True when the utterance points at an app or a phone setting we can navigate to."""
    text = strip_leading_correction(transcript)
    return bool(
        prematched_app
        or llm_app
        or _infer_known_app_name(text)
        or _has_system_setting_keyword(text)
    )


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

    # Check refused / unsupported sensitive & destructive intents immediately
    if is_refused_intent(transcript) or is_unsupported_action(transcript):
        return {
            "intent_class": "unsupported_sensitive",
            "goal": transcript,
            "directive": SpeakDirective(
                speech_text=(
                    "Mannikkavum, panam anuppuvadhu alladhu OTP "
                    "pagirvadhu naan seiya maatten."
                ),
                caption_text="Sorry, I cannot help with payments, OTPs, or deleting accounts.",
            ).model_dump(),
        }

    # Fast path for local/cloud quick replies (yes/no/repeat/show_again/stop) — skip LLM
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
        if quick_cmd in ("REPEAT", "SHOW_AGAIN"):
            if state.directive is not None:
                return {"control_command": quick_cmd, "directive": state.directive}
            msg = get_message("repeat_fallback", lang)
            return {
                "intent_class": "chitchat",
                "control_command": quick_cmd,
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
    installed_summary = _format_installed_apps(transcript, state.device_apps, limit=150)
    apps_block = f"Installed apps on phone: {installed_summary}\n" if installed_summary else ""
    prematched_app = _infer_known_app_name(transcript) or _match_installed_app_label(
        transcript, state.device_apps
    )

    # Multi-turn clarification follow-up: user previously gave a goal ("increase font size")
    # and now replies with the chosen app chip ("WhatsApp", "in WhatsApp", or "Phone Settings").
    prior_goal = (state.goal or "").strip()
    stripped_app_reply = re.sub(
        r"^(?:in|on|use|open|for|phone)\s+",
        "",
        transcript.lower().rstrip(".,!?।"),
    ).strip()
    if state.app is None and prior_goal and len(transcript.split()) <= 3:
        chosen_app = prematched_app or _infer_known_app_name(transcript)
        if chosen_app is None and (
            stripped_app_reply in ("settings", "phone settings")
        ):
            chosen_app = "Settings"
        if chosen_app is not None and (
            stripped_app_reply == chosen_app.lower()
            or transcript.lower().rstrip(".,!?।") == chosen_app.lower()
            or chosen_app == "Settings"
        ):
            return {
                "intent_class": "task",
                "app": chosen_app,
                "goal": prior_goal,
                "plan": None,
                "high_level_plan": [],
                "grounding_source_urls": [],
                "live_agent_active": False,
                "nav_destination_id": None,
                "plan_ahead": False,
                "current_step": 0,
                "failures_this_step": 0,
                "steps_done": [],
                "turns": [*state.turns[-5:], {"role": "user", "text": transcript}],
            }

    # Category ambiguity resolution against verified installed apps
    if prematched_app is None and _infer_known_app_name(transcript) is None:
        cat_apps = _resolve_category_apps(transcript, state.device_apps)
        if len(cat_apps) == 1:
            return {
                "intent_class": "task",
                "app": cat_apps[0],
                "goal": transcript,
                "plan": None,
                "high_level_plan": [],
                "grounding_source_urls": [],
                "live_agent_active": False,
                "nav_destination_id": None,
                "plan_ahead": False,
                "current_step": 0,
                "failures_this_step": 0,
                "steps_done": [],
                "turns": [*state.turns[-5:], {"role": "user", "text": transcript}],
            }
        if len(cat_apps) >= 2:
            return {
                "intent_class": "task",
                "app": None,
                "goal": transcript,
                "plan": None,
                "high_level_plan": [],
                "live_agent_active": False,
                "directive": AskDirective(
                    speech_text="Endha app-la idha pannanum?",
                    caption_text="Which app would you like to use?",
                    chips=cat_apps[:3],
                ).model_dump(),
            }
    system_prefix = (
        f"{SYSTEM_PROMPT_V1}\n\n"
        "Classify the user utterance and extract app and goal.\n"
        "- Respond in the user's selected `User language` (if `en`, keep English; "
        "do NOT reply in Tamil or Hindi when `User language` is `en`).\n"
        "- Actionable questions phrased like 'how to <do X> in <app>' or "
        "'how do I <do X> on <app>' are `intent_class='task'` with `app` and `goal`, "
        "NOT `how_to_question`.\n"
        "- NEVER classify messaging, chatting, calling, or general app questions as "
        "`unsupported_sensitive`. Only use `unsupported_sensitive` for sending money, "
        "UPI PINs, bank transfers, passwords, or OTP sharing.\n"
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
    prior_ctx = f"Prior goal/context: {prior_goal}\n" if prior_goal else ""
    prompt = (
        f"{apps_block}"
        f"{prior_ctx}"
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
        if is_chitchat_utterance(transcript):
            return {
                "intent_class": "chitchat",
                "app": None,
                "goal": None,
                "gemini_calls": gemini_calls,
                "turns": [*state.turns[-5:], {"role": "user", "text": transcript}],
            }
        if is_question_utterance(transcript) and not _names_an_app_or_setting(
            transcript, None, prematched_app
        ):
            return {
                "intent_class": "how_to_question",
                "app": None,
                "goal": transcript,
                "gemini_calls": gemini_calls,
                "turns": [*state.turns[-5:], {"role": "user", "text": transcript}],
            }
        if is_bare_or_unclear_utterance(transcript):
            return {
                "intent_class": "task",
                "app": None,
                "goal": transcript,
                "gemini_calls": gemini_calls,
                "directive": AskDirective(
                    speech_text="Idhula enna pannanum? Konjam theliva sollunga.",
                    caption_text="What exactly would you like me to help with?",
                    chips=_default_app_chips(state.device_apps),
                ).model_dump(),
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

    # Never override greetings/chitchat or informational questions into app tasks.
    if is_chitchat_utterance(transcript):
        return {
            "intent_class": "chitchat",
            "app": None,
            "goal": None,
            "answer_speech": parsed.answer_speech,
            "answer_caption": parsed.answer_caption,
            "gemini_calls": gemini_calls,
            "turns": [*state.turns[-5:], {"role": "user", "text": transcript}],
        }

    # "How to X in <app>" is a navigation task, never a text-only answer.
    if is_question_utterance(transcript) and not _names_an_app_or_setting(
        transcript, parsed.app, prematched_app
    ):
        return {
            "intent_class": "how_to_question",
            "app": None,
            "goal": transcript,
            "answer_speech": parsed.answer_speech,
            "answer_caption": parsed.answer_caption,
            "gemini_calls": gemini_calls,
            "turns": [*state.turns[-5:], {"role": "user", "text": transcript}],
        }

    resolved_app = parsed.app
    intent_class = parsed.intent_class
    goal = parsed.goal
    ambiguous_app = parsed.ambiguous_app

    if (
        intent_class == "task"
        and is_bare_or_unclear_utterance(transcript)
        and not (parsed.app and parsed.goal and parsed.goal != transcript)
    ):
        return {
            "intent_class": "task",
            "app": None,
            "goal": goal or transcript,
            "gemini_calls": gemini_calls,
            "directive": AskDirective(
                speech_text="Idhula enna pannanum? Konjam theliva sollunga.",
                caption_text="What exactly would you like me to help with?",
                chips=parsed.chips or _default_app_chips(state.device_apps),
            ).model_dump(),
        }

    effective_transcript = strip_leading_correction(transcript)
    inferred_app = (
        prematched_app
        or resolved_app
        or _infer_known_app_name(effective_transcript)
        or ("Settings" if _has_system_setting_keyword(effective_transcript) else None)
    )

    # Guard against LLM falsely classifying non-payment/non-OTP queries as unsupported_sensitive
    if (
        intent_class == "unsupported_sensitive"
        and not is_refused_intent(transcript)
        and not is_unsupported_action(transcript)
        and not is_refused_intent(goal)
    ):
        if inferred_app is not None:
            intent_class = "task"
            resolved_app = inferred_app
            goal = goal or transcript
            ambiguous_app = False
        else:
            intent_class = "how_to_question"
            resolved_app = None
            goal = goal or transcript

    # Recover false out_of_scope or hallucinated unsupported_sensitive for benign task transcripts.
    if (
        intent_class in ("out_of_scope", "unsupported_sensitive")
        and not is_question_utterance(transcript)
        and not is_refused_intent(transcript)
        and not is_unsupported_action(transcript)
        and (
            prematched_app is not None
            or _infer_known_app_name(effective_transcript) is not None
            or _has_system_setting_keyword(effective_transcript)
        )
    ):
        intent_class = "task"
        resolved_app = inferred_app
        goal = goal or transcript
        ambiguous_app = False

    if not resolved_app and not ambiguous_app and intent_class == "task":
        resolved_app = inferred_app

    if ambiguous_app or (intent_class == "task" and not resolved_app):
        # J7: one clarifying question with chips
        return {
            "intent_class": "task",
            "app": None,
            "goal": goal,
            "gemini_calls": gemini_calls,
            "directive": AskDirective(
                speech_text="Endha app-la idha pannanum?",
                caption_text="Which app should I help you with?",
                chips=parsed.chips or _default_app_chips(state.device_apps),
            ).model_dump(),
        }

    return {
        "intent_class": intent_class,
        "app": resolved_app,
        "goal": goal,
        "directive": None,
        "answer_speech": parsed.answer_speech,
        "answer_caption": parsed.answer_caption,
        "plan": None,
        "high_level_plan": [],
        "grounding_source_urls": [],
        "live_agent_active": False,
        "nav_destination_id": None,
        "plan_ahead": False,
        "current_step": 0,
        "failures_this_step": 0,
        "steps_done": [],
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
