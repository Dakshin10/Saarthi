"""Phase 12: Swappable code-mixed (Tanglish/Hinglish) transcript normalizer."""
from __future__ import annotations

import re
from dataclasses import dataclass
from typing import Protocol


@dataclass(frozen=True)
class NormalizedTranscript:
    original: str
    english_gloss: str
    native_script: str

    @property
    def variants(self) -> list[str]:
        seen: set[str] = set()
        out: list[str] = []
        for item in (self.original, self.english_gloss, self.native_script):
            cleaned = item.strip()
            if cleaned and cleaned not in seen:
                seen.add(cleaned)
                out.append(cleaned)
        return out


class TranscriptNormalizer(Protocol):
    def normalize(self, text: str, language: str = "ta_mixed") -> NormalizedTranscript:
        """Normalize raw/code-mixed speech text into original, English gloss, and native script."""
        ...


_TANGLISH_TO_EN: list[tuple[str, str]] = [
    (r"\bezhu?thu\b", "font"),
    (r"\bperusa\b", "bigger"),
    (r"\bchinnadha\b", "smaller"),
    (r"\bmaathanum\b", "change"),
    (r"\bazhikkanum\b", "delete"),
    (r"\bpodanum\b", "set"),
    (r"\bpannanum\b", "do"),
    (r"\bvenum\b", "want"),
    (r"\bkedaikuma\b", "available"),
    (r"\boff pannu\b", "turn off"),
    (r"\bon pannu\b", "turn on"),
    (r"\bpaakkanum\b", "view"),
    (r"\banuppanum\b", "send"),
    (r"\bmareikkanum\b", "hide"),
    (r"\bthiranum\b", "open"),
    (r"-la\b", " in"),
    (r"-oda\b", " of"),
]

_HINGLISH_TO_EN: list[tuple[str, str]] = [
    (r"\bbada karna hai\b", "make bigger"),
    (r"\bbada kaise karein\b", "how to make bigger"),
    (r"\bbadalna hai\b", "change"),
    (r"\bkaise karein\b", "how to"),
    (r"\bband karna\b", "turn off"),
    (r"\bchalu karna\b", "turn on"),
    (r"\bhatao\b", "remove"),
    (r"\bchhupao\b", "hide"),
    (r"\bchupana hai\b", "hide"),
    (r"\bdekhna hai\b", "view"),
    (r"\bbhejna hai\b", "send"),
    (r"\blagana hai\b", "set"),
    (r"\bkam karna hai\b", "reduce"),
    (r"\bmein\b", "in"),
    (r"\bme\b", "in"),
    (r"\bka\b", "of"),
]

_EN_TO_TA: list[tuple[str, str]] = [
    ("font", "எழுத்து"),
    ("bigger", "பெரிதாக"),
    ("change", "மாற்று"),
    ("delete", "நீக்கு"),
    ("hide", "மறை"),
    ("turn off", "நிறுத்து"),
    ("turn on", "இயக்கு"),
    ("alarm", "அலாரம்"),
    ("caption", "வசனம்"),
]

_EN_TO_HI: list[tuple[str, str]] = [
    ("font", "फ़ॉन्ट"),
    ("bigger", "बड़ा"),
    ("change", "बदलें"),
    ("delete", "हटाएं"),
    ("hide", "छुपाएं"),
    ("turn off", "बंद करें"),
    ("turn on", "चालू करें"),
    ("alarm", "अलार्म"),
    ("caption", "कैप्शन"),
]


class RuleBasedTranscriptNormalizer:
    """Fast deterministic code-mixed normalizer for Tanglish and Hinglish."""

    def normalize(self, text: str, language: str = "ta_mixed") -> NormalizedTranscript:
        original = " ".join((text or "").split())
        if not original:
            return NormalizedTranscript(original="", english_gloss="", native_script="")

        gloss = original
        for pat, repl in _TANGLISH_TO_EN + _HINGLISH_TO_EN:
            gloss = re.sub(pat, repl, gloss, flags=re.IGNORECASE)
        gloss = " ".join(gloss.split())

        native = gloss
        lang_low = (language or "").lower()
        mapping = _EN_TO_HI if lang_low.startswith("hi") else _EN_TO_TA
        for en_tok, nat_tok in mapping:
            native = re.sub(rf"\b{re.escape(en_tok)}\b", nat_tok, native, flags=re.IGNORECASE)
        native = " ".join(native.split())

        return NormalizedTranscript(
            original=original,
            english_gloss=gloss,
            native_script=native,
        )


_NORMALIZER: TranscriptNormalizer = RuleBasedTranscriptNormalizer()


def get_transcript_normalizer() -> TranscriptNormalizer:
    return _NORMALIZER


def set_transcript_normalizer(normalizer: TranscriptNormalizer) -> None:
    global _NORMALIZER
    _NORMALIZER = normalizer
