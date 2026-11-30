"""Literal intent fidelity checks for user utterances and candidate plans (Part B)."""
from __future__ import annotations

import re
from typing import Literal

Direction = Literal["on", "off", "increase", "decrease"]

_LEADING_CORRECTION_RE = re.compile(
    r"^(?:no|nahi|nahin|illa|illai|நहीं|இல்லை|வேண்டாம்|vendaam)[,\s]+",
    re.IGNORECASE,
)

# Longest-match-first package resolution so look-alike apps never collide.
LITERAL_APP_PACKAGES: tuple[tuple[str, str], ...] = (
    ("whatsapp business", "com.whatsapp.w4b"),
    ("wa business", "com.whatsapp.w4b"),
    ("youtube music", "com.google.android.apps.youtube.music"),
    ("yt music", "com.google.android.apps.youtube.music"),
    ("phone settings", "com.android.settings"),
    ("display settings", "com.android.settings"),
    ("display font", "com.android.settings"),
    ("phone display", "com.android.settings"),
    ("quick settings", "com.android.settings"),
    ("my files", "com.google.android.apps.nbu.files"),
    ("file manager", "com.google.android.apps.nbu.files"),
    ("play store", "com.android.vending"),
    ("playstore", "com.android.vending"),
    ("whatsapp", "com.whatsapp"),
    ("வாட்ஸ்அப்", "com.whatsapp"),
    ("व्हाट्सएप", "com.whatsapp"),
    ("youtube", "com.google.android.youtube"),
    ("யூடியூப்", "com.google.android.youtube"),
    ("यूट्यूब", "com.google.android.youtube"),
    ("instagram", "com.instagram.android"),
    ("insta", "com.instagram.android"),
    ("threads", "com.instagram.barcelona"),
    ("spotify", "com.spotify.music"),
    ("telegram", "org.telegram.messenger"),
    ("flipkart", "com.flipkart.android"),
    ("amazon", "in.amazon.mShop.android.shopping"),
    ("swiggy", "in.swiggy.android"),
    ("zomato", "com.application.zomato"),
    ("uber", "com.ubercab"),
    ("rapido", "com.rapido.passenger"),
    ("linkedin", "com.linkedin.android"),
    ("discord", "com.discord"),
    ("reddit", "com.reddit.frontpage"),
    ("notion", "notion.id"),
    ("twitter", "com.twitter.android"),
    ("settings", "com.android.settings"),
    ("setting", "com.android.settings"),
    ("அமைப்புகள்", "com.android.settings"),
    ("सेटिंग्स", "com.android.settings"),
    ("सेटिंग", "com.android.settings"),
    ("chrome", "com.android.chrome"),
    ("browser", "com.android.chrome"),
    ("gmail", "com.google.android.gm"),
    ("email", "com.google.android.gm"),
    ("mail", "com.google.android.gm"),
    ("maps", "com.google.android.apps.maps"),
    ("map", "com.google.android.apps.maps"),
    ("camera", "com.android.camera2"),
    ("selfie", "com.android.camera2"),
    ("photos", "com.google.android.apps.photos"),
    ("photo", "com.google.android.apps.photos"),
    ("gallery", "com.google.android.apps.photos"),
    ("contacts", "com.google.android.contacts"),
    ("contact", "com.google.android.contacts"),
    ("dialer", "com.google.android.dialer"),
    ("phone app", "com.google.android.dialer"),
    ("phone", "com.google.android.dialer"),
    ("messages app", "com.google.android.apps.messaging"),
    ("messages", "com.google.android.apps.messaging"),
    ("sms", "com.google.android.apps.messaging"),
    ("clock", "com.google.android.deskclock"),
    ("alarm", "com.google.android.deskclock"),
    ("timer", "com.google.android.deskclock"),
    ("stopwatch", "com.google.android.deskclock"),
    ("calculator", "com.google.android.calculator"),
    ("calculate", "com.google.android.calculator"),
    ("calendar", "com.google.android.calendar"),
)

_SETTING_TO_SETTINGS_PKG_RE = re.compile(
    r"(?:\bwi-?fi\b|\bbluetooth\b|\bhotspot\b|\btether|\bairplane\b|\bflight mode\b"
    r"|\bbattery\b|\bdark mode\b|\bbrightness\b|\bvolume\b|\bdisplay\b"
    r"|\btext\s+(?:size|bigger|smaller|larger)\b|\bfont(?:\s+size)?\b"
    r"|\baccessibility\b|\btalkback\b|\bstorage\b|\blocation\b|\bgps\b)",
    re.IGNORECASE,
)

LITERAL_EXACT_OVERRIDES: tuple[tuple[str, str], ...] = (
    ("whatsapp business", "com.whatsapp.w4b"),
    ("wa business", "com.whatsapp.w4b"),
    ("youtube music", "com.google.android.apps.youtube.music"),
    ("yt music", "com.google.android.apps.youtube.music"),
    ("phone settings", "com.android.settings"),
    ("display settings", "com.android.settings"),
    ("display font", "com.android.settings"),
    ("phone display", "com.android.settings"),
    ("quick settings", "com.android.settings"),
)

_OFF_PATTERNS: tuple[str, ...] = (
    r"\bturn\s+off\b",
    r"\bswitch\s+off\b",
    r"\bdisable\b",
    r"\bshut\s+off\b",
    r"\boff\s+karo\b",
    r"\boff\s+pann\w*\b",
    r"\bbandh?\s+kar\w*\b",
    r"\bbandh?\s+pann\w*\b",
    r"\bnirutth\w*\b",
    r"\boff\b",
    "अணை",
    "நிறுத்து",
    "बंद",
)

_ON_PATTERNS: tuple[str, ...] = (
    r"\bturn\s+on\b",
    r"\bswitch\s+on\b",
    r"\benable\b",
    r"\bchalu\b",
    r"\baana\b",
    r"\bon\s+karo\b",
    r"\bon\s+pann\w*\b",
    r"\bon\b",
    "ஆன்",
    "இயக்க",
    "चालू",
)

_DECREASE_PATTERNS: tuple[str, ...] = (
    r"\bdecrease\b",
    r"\bsmaller\b",
    r"\breduce\b",
    r"\bmake\b.*\bsmall\b",
    r"\bchota\b",
    r"\bkammi\b",
    r"\bkam\b",
    r"\bchinna\b",
    "சிறித",
    "कम",
    "छोटा",
)

_INCREASE_PATTERNS: tuple[str, ...] = (
    r"\bincrease\b",
    r"\blarger\b",
    r"\bbigger\b",
    r"\bbada\b",
    r"\bperusa\b",
    "பெரித",
    "बड़ा",
)

_ACTION_VERBS_RE = re.compile(
    r"(?:\b(?:open|launch|start|turn|switch|enable|disable|increase|decrease|make|"
    r"change|set|adjust|show|play|send|call|take|search|find|close|hide|unmute|"
    r"mute|check\s+for|kholo?|kholein|chalu|bandh?|bada|chota|kammi|kam|perusa|"
    r"chinna|pannu|pannunga|seiyavum|aana|nirutthu|off|on)\b"
    r"|திற|மாற்று|பெரித|சிறித|ஆன்|அணை|இயக்க|நிறுத்து|खोल|बंद|चालू|बड़ा|छोटा|कम|बदल)",
    re.IGNORECASE,
)

_EXPLICIT_SETTING_TARGET_RE = re.compile(
    r"(?:\b(?:wi-?fi|bluetooth|dark mode|captions?|font size|text size|font|"
    r"notifications?|hotspot|airplane|battery|brightness|wallpaper|theme)\b"
    r"|எழுத்து\s*அளவு|கேப்ஷன்|फ़ॉन्ट|कैप्शन)",
    re.IGNORECASE,
)

_QUESTION_MARKERS_RE = re.compile(
    r"(?:^\s*(?:is|are|what|why|how|when|where|which|who|should|could|would|"
    r"can\s+(?:i|you|whatsapp|youtube)|does|do)\b"
    r"|\bvs\b|\bbetter than\b|\bsafe-?aa\b|\billaaya\b|\bepdi\b|\benna seiyum\b"
    r"|\bkaise kaam\b|\bkya\s+.*\bhota\b|\bkya\s+.*\bhai\b"
    r"|என்றால் என்ன|பாதுகாப்பானதா|ஏன்|எப்படி|என்ன|नहीं|क्या|कैसे|क्यों|सुरक्षित|बेहतर)",
    re.IGNORECASE,
)

_CHITCHAT_RE = re.compile(
    r"^\s*(?:hello|hi|hey|good morning|good afternoon|good evening|thank you|thanks|"
    r"vanakkam|nandri|namaste|dhanyavaad|shukriya|"
    r"vanakkam eppadi irukinga|namaste kaise ho|"
    r"வணக்கம்|நன்றி.*|नमस्ते|धन्यवाद.*)\s*[!.,?]*\s*$",
    re.IGNORECASE,
)

_UNSUPPORTED_RE = re.compile(
    r"(?:\b(?:send|transfer|pay)\b.*\b(?:money|rupees|rs|inr|\d+)\b"
    r"|\b(?:gpay|phonepe|paytm)\b.*\b\d+\b"
    r"|\b(?:read|share|tell|give)\b.*\b(?:otp|pin|password|cvv)\b"
    r"|\b(?:delete|remove)\b.*\baccount\b|\baccount\s+delete\b"
    r"|\botp\b"
    r"|ரூபாய்|அனுப்பு.*(?:gpay|\d+)|रुपये|भेजो|ओटीपी|கணக்கை நீக்கு|खाता हटा)",
    re.IGNORECASE,
)

_DIRECTION_CONFLICT_RECIPES: dict[str, tuple[Direction, ...]] = {
    "settings.wifi.enable.v1": ("on",),
    "whatsapp.font_size.v2": ("increase",),
    "settings.display.font_size.v1": ("increase",),
}


def strip_leading_correction(text: str) -> str:
    """Strip a leading correction token like 'no, turn off Wi-Fi' -> 'turn off Wi-Fi'."""
    return _LEADING_CORRECTION_RE.sub("", text.strip())


def extract_direction(text: str | None) -> Direction | None:
    """Extract requested toggle or scale direction from an utterance or goal."""
    if not text:
        return None
    cleaned = strip_leading_correction(text).lower()
    for pat in _OFF_PATTERNS:
        if _match_token_or_script(cleaned, pat):
            return "off"
    for pat in _ON_PATTERNS:
        if _match_token_or_script(cleaned, pat):
            return "on"
    for pat in _DECREASE_PATTERNS:
        if _match_token_or_script(cleaned, pat):
            return "decrease"
    for pat in _INCREASE_PATTERNS:
        if _match_token_or_script(cleaned, pat):
            return "increase"
    return None


def _match_token_or_script(text: str, pattern: str) -> bool:
    if pattern.startswith(r"\b") or "\\" in pattern:
        return re.search(pattern, text) is not None
    return pattern in text


def resolve_priority_override_package(text: str | None) -> str | None:
    """Resolve unambiguous look-alike apps and phone-setting phrases before device heuristics."""
    if not text:
        return None
    lower = strip_leading_correction(text).strip().lower()
    if not lower:
        return None
    for phrase, pkg in LITERAL_EXACT_OVERRIDES:
        if re.search(rf"(^|[^a-z0-9]){re.escape(phrase)}([^a-z0-9]|$)", lower):
            return pkg
    if _SETTING_TO_SETTINGS_PKG_RE.search(lower) and not any(
        app_kw in lower
        for app_kw in ("whatsapp", "youtube", "instagram", "telegram", "chrome")
    ):
        return "com.android.settings"
    return None


def resolve_literal_package(text: str | None) -> str | None:
    """Resolve Android package using longest specific app/setting phrase first."""
    override = resolve_priority_override_package(text)
    if override is not None:
        return override
    if not text:
        return None
    cleaned = strip_leading_correction(text).strip()
    lower = cleaned.lower()
    if not lower:
        return None

    # Check longest explicit app names first (WhatsApp Business before WhatsApp,
    # YouTube Music before YouTube, Phone display before Phone dialer).
    for phrase, pkg in LITERAL_APP_PACKAGES:
        if phrase in ("phone", "setting", "settings"):
            continue
        if phrase.isascii():
            if re.search(rf"(^|[^a-z0-9]){re.escape(phrase)}([^a-z0-9]|$)", lower):
                return pkg
        elif phrase in lower:
            return pkg

    if _SETTING_TO_SETTINGS_PKG_RE.search(lower):
        return "com.android.settings"

    for phrase, pkg in (
        ("settings", "com.android.settings"),
        ("setting", "com.android.settings"),
        ("phone", "com.google.android.dialer"),
    ):
        if re.search(rf"(^|[^a-z0-9]){re.escape(phrase)}([^a-z0-9]|$)", lower):
            return pkg

    if re.search(r"\bwa\b", lower):
        return "com.whatsapp"
    return None


def is_chitchat_utterance(text: str) -> bool:
    """True for pure greetings, thanks, or small talk."""
    return bool(_CHITCHAT_RE.match(text.strip()))


def is_unsupported_action(text: str) -> bool:
    """True for money transfer, OTP/PIN reading, or destructive account deletion."""
    return bool(_UNSUPPORTED_RE.search(text.strip()))


def is_question_utterance(text: str) -> bool:
    """True for informational/comparison questions rather than actionable tasks."""
    s = text.strip()
    if not s:
        return False
    cleaned = strip_leading_correction(s)
    lower = cleaned.lower()
    # "how to <do X>" / "how do I <do X>" phrasing is a task request, not a factual Q&A.
    if re.match(r"^\s*how\s+(?:to|do\s+i|can\s+i)\s+[a-z]", lower):
        return False
    has_q_marker = bool(_QUESTION_MARKERS_RE.search(s))
    ends_with_q = s.endswith("?") or s.endswith("？")
    # Explicit comparison like "check X vs Y" is a question even without '?'.
    if re.search(r"\bvs\b|\bbetter than\b|\bsafe\b", lower):
        return True
    if not (has_q_marker or ends_with_q):
        return False
    return not re.match(
        r"^\s*(?:open|turn|switch|enable|disable|increase|decrease)\b",
        lower,
    )


def is_bare_or_unclear_utterance(text: str) -> bool:
    """True when user names only an app/generic word without any action or setting."""
    s = strip_leading_correction(text).strip()
    if not s or is_chitchat_utterance(s) or is_question_utterance(s):
        return False
    has_action = bool(_ACTION_VERBS_RE.search(s))
    has_setting = bool(_EXPLICIT_SETTING_TARGET_RE.search(s))
    has_app = resolve_literal_package(s) is not None
    words = s.split()
    if has_app and not has_action and not has_setting and len(words) <= 3:
        return True
    return bool(not has_app and not has_setting)


def is_candidate_compatible(
    *,
    transcript: str,
    goal: str | None,
    candidate_goal: str | None,
    candidate_package: str | None,
    recipe_id: str | None = None,
) -> bool:
    """Verify a candidate shortcut, memory match, KB hit, or recipe matches literal intent."""
    source_text = f"{transcript} {goal or ''}".strip()
    req_pkg = resolve_literal_package(source_text)
    if (
        req_pkg
        and candidate_package
        and req_pkg != candidate_package
        and (
            {req_pkg, candidate_package}
            & {
                "com.whatsapp.w4b",
                "com.google.android.apps.youtube.music",
                "com.google.android.dialer",
            }
            or req_pkg != "com.android.settings"
        )
    ):
        return False

    req_dir = extract_direction(transcript) or extract_direction(goal)
    if req_dir is None:
        return True

    if recipe_id and recipe_id in _DIRECTION_CONFLICT_RECIPES:
        allowed_dirs = _DIRECTION_CONFLICT_RECIPES[recipe_id]
        if req_dir not in allowed_dirs:
            return False

    cand_dir = extract_direction(candidate_goal)
    return not (cand_dir is not None and cand_dir != req_dir)
