"""Speech style linter and respond_node (P10, J4, 04 §8)."""
from __future__ import annotations

import re
from typing import Any

from app.agent.state import SessionState

MAX_SPEECH_WORDS = 15

JARGON_REPLACEMENTS: dict[str, str] = {
    "navigate to": "go to",
    "navigate": "go",
    "overflow menu": "three dots",
    "hamburger menu": "three lines",
    "ellipsis": "three dots",
    "toolbar": "top bar",
    "dialog": "box",
    "toggle": "switch",
}


def lint_speech_text(text: str) -> str:
    """
    Enforce Saarthi speech style rules:
    - Replace technical jargon with plain words.
    - Enforce <= 15 words (truncate to first sentence / <= 15 words, J4).
    """
    cleaned = text.strip()
    for jargon, plain in JARGON_REPLACEMENTS.items():
        cleaned = re.sub(
            rf"\b{re.escape(jargon)}\b", plain, cleaned, flags=re.IGNORECASE
        )

    words = cleaned.split()
    if len(words) <= MAX_SPEECH_WORDS:
        return cleaned

    # Try keeping only the first sentence if it fits
    first_sentence = re.split(r"(?<=[.!?])\s+", cleaned, maxsplit=1)[0]
    first_words = first_sentence.split()
    if 1 <= len(first_words) <= MAX_SPEECH_WORDS:
        return first_sentence

    return " ".join(words[:MAX_SPEECH_WORDS]).rstrip(",;:") + "."


def has_jargon(text: str) -> bool:
    lower = text.lower()
    return any(
        re.search(rf"\b{re.escape(j)}\b", lower) for j in JARGON_REPLACEMENTS
    )


async def respond_node(state: SessionState) -> dict[str, Any]:
    """Apply style lint to outgoing directive speech_text and increment directive_count."""
    directive = dict(state.directive) if state.directive else None
    if directive and "speech_text" in directive and isinstance(
        directive["speech_text"], str
    ):
        directive["speech_text"] = lint_speech_text(directive["speech_text"])

    return {
        "directive": directive,
        "directive_count": state.directive_count + 1,
    }
