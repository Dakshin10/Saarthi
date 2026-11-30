"""Phase 7: Groq-powered high-level plan for uncrawled tasks."""
from __future__ import annotations

import re

from app.core.config import get_settings
from app.core.logging import get_logger
from app.integrations.groq_client import call_groq_text

log = get_logger(__name__)

_STEP_PREFIX_RE = re.compile(r"^\s*(?:\d+[\.\)]\s*|[-*•]\s*)")
_JSON_ARTIFACT_TOKENS = ('"target_id"', '"speech_text"', '"caption_text"', '"action":')

_GROUNDED_PLAN_SYSTEM_PREFIX = (
    "You are Saarthi, a calm smartphone guide for elderly users in India.\n"
    "Given an Android task and app name, output ONLY 4 to 6 short, concrete "
    "step-by-step instructions as a numbered list (1., 2., 3., ...), one step per line.\n"
    "Do NOT output JSON, code, curly braces, or field names like target_id or speech_text.\n"
    "Do NOT ask for a screenshot; give the standard Android UI steps clearly."
)


def parse_grounded_steps(raw_text: str) -> list[str]:
    """Extract 3-7 clean, concise step lines from model output."""
    lines: list[str] = []
    for raw_line in (raw_text or "").splitlines():
        cleaned = _STEP_PREFIX_RE.sub("", raw_line).strip()
        if not cleaned or len(cleaned) < 4:
            continue
        if cleaned[0] in ("{", "}", "[", "]", '"') or any(
            tok in cleaned for tok in _JSON_ARTIFACT_TOKENS
        ):
            continue
        # Strip markdown bolding and trailing periods
        cleaned = cleaned.replace("**", "").strip()
        if cleaned.lower().startswith(("here are", "steps:", "note:", "source")):
            continue
        lines.append(cleaned)
    if len(lines) > 7:
        lines = lines[:7]
    return lines


async def call_groq_grounded_plan(
    prompt: str,
    timeout_seconds: float | None = None,
) -> tuple[str, list[str]]:
    """Call Groq LLM for high-level navigation steps, returning (text, source_urls)."""
    settings = get_settings()
    text = await call_groq_text(
        prompt,
        timeout_seconds=timeout_seconds or settings.llm_plan_timeout_seconds,
        temperature=0.2,
        tier="reasoning",
        reasoning_effort="medium",
        system_prefix=_GROUNDED_PLAN_SYSTEM_PREFIX,
    )
    return text, []


async def fetch_grounded_high_level_plan(
    goal: str,
    app: str | None = None,
    language: str = "en",
    *,
    transcript: str | None = None,
) -> tuple[list[str], list[str]]:
    """Return (2-6 high-level steps, source_urls) for an uncrawled task."""
    clean_goal = (goal or "").strip()
    clean_transcript = (transcript or "").strip()
    if not clean_goal and not clean_transcript:
        return [], []

    effective_goal = (
        clean_transcript
        if clean_transcript and len(clean_transcript) > len(clean_goal)
        else clean_goal
    )
    app_name = (app or "").strip()
    app_hint = f" in {app_name}" if app_name else ""
    first_step_rule = (
        f'Step 1 MUST be "Open {app_name}".\n'
        if app_name
        else ""
    )
    prompt = (
        f"Give 4 to 6 concrete tap-by-tap steps for an Android user to: "
        f"{effective_goal}{app_hint}.\n"
        f"{first_step_rule}"
        "Name the actual Android buttons, icons, tabs, or menus (for example: "
        '"Tap the Messenger icon at the top right", "Tap a friend\'s chat", '
        '"Type your message", "Tap Send").\n'
        f"Language: {language}. Plain simple words, one step per line, "
        "no URLs or markdown headings."
    )
    raw_text, urls = await call_groq_grounded_plan(prompt)
    steps = parse_grounded_steps(raw_text)
    if len(steps) < 2:
        return [], urls
    return steps, urls


def build_grounded_confirm_chips(language: str) -> list[str]:
    if language == "ta":
        return ["தொடங்கு", "ரத்து"]
    if language == "hi":
        return ["शुरू करें", "रद्द करें"]
    return ["Start", "Cancel"]


def build_grounded_confirm_speech(goal: str, step_count: int, language: str) -> tuple[str, str]:
    short_goal = " ".join(goal.split()[:7])
    if language == "ta":
        txt = f"{short_goal}. {step_count} படிகள். தொடங்கலாமா?"
        return txt, txt
    if language == "hi":
        txt = f"{short_goal}. {step_count} कदम। शुरू करें?"
        return txt, txt
    txt = f"{short_goal}. {step_count} steps. Ready to start?"
    return txt, txt
