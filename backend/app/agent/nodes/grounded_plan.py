"""Phase 7: Gemini Google-Search-grounded high-level plan for uncrawled tasks."""
from __future__ import annotations

import asyncio
import re

from app.core.config import get_settings
from app.core.logging import get_logger

log = get_logger(__name__)

_STEP_PREFIX_RE = re.compile(r"^\s*(?:\d+[\.\)]\s*|[-*•]\s*)")


def parse_grounded_steps(raw_text: str) -> list[str]:
    """Extract 3-7 clean, concise step lines from grounded model output."""
    lines: list[str] = []
    for raw_line in (raw_text or "").splitlines():
        cleaned = _STEP_PREFIX_RE.sub("", raw_line).strip()
        if not cleaned or len(cleaned) < 4:
            continue
        # Strip markdown bolding and trailing periods
        cleaned = cleaned.replace("**", "").strip()
        if cleaned.lower().startswith(("here are", "steps:", "note:", "source")):
            continue
        lines.append(cleaned)
    if len(lines) > 7:
        lines = lines[:7]
    return lines


async def call_gemini_search_grounded(
    prompt: str,
    timeout_seconds: float | None = None,
) -> tuple[str, list[str]]:
    """Call Gemini with Google Search grounding enabled, returning (text, source_urls)."""
    settings = get_settings()
    if not settings.gemini_api_key:
        return "", []
    timeout = timeout_seconds or settings.gemini_resolve_timeout_seconds
    try:
        from google import genai
        from google.genai import types

        client = genai.Client(api_key=settings.gemini_api_key)

        def _invoke() -> tuple[str, list[str]]:
            resp = client.models.generate_content(
                model=settings.gemini_model,
                contents=prompt,
                config=types.GenerateContentConfig(
                    tools=[types.Tool(google_search=types.GoogleSearch())],
                    temperature=0.2,
                ),
            )
            text = (getattr(resp, "text", None) or "").strip()
            urls: list[str] = []
            candidates = getattr(resp, "candidates", None) or []
            if candidates:
                meta = getattr(candidates[0], "grounding_metadata", None)
                chunks = getattr(meta, "grounding_chunks", None) or []
                for ch in chunks:
                    web = getattr(ch, "web", None)
                    uri = getattr(web, "uri", None) if web else None
                    if isinstance(uri, str) and uri.startswith("http"):
                        urls.append(uri)
            return text, urls

        return await asyncio.wait_for(asyncio.to_thread(_invoke), timeout=timeout)
    except Exception as exc:
        log.warning("grounded_plan_failed", error=type(exc).__name__)
        return "", []


async def fetch_grounded_high_level_plan(
    goal: str,
    app: str | None = None,
    language: str = "en",
) -> tuple[list[str], list[str]]:
    """Return (3-7 high-level steps, grounding_source_urls) for an uncrawled task."""
    clean_goal = (goal or "").strip()
    if not clean_goal:
        return [], []

    app_hint = f" in {app}" if app else ""
    prompt = (
        f"Give a short 3 to 6 step guide for an Android user to: {clean_goal}{app_hint}.\n"
        f"Language: {language}. Plain simple words, one step per line, no URLs."
    )
    raw_text, urls = await call_gemini_search_grounded(prompt)
    steps = parse_grounded_steps(raw_text)
    if len(steps) < 3:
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
