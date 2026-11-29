"""Safety policy — risk tier computation and enforcement."""
from __future__ import annotations

import re
from typing import Literal

RiskTier = Literal["none", "low", "medium", "high", "blocked"]

# Labels / screen classes that always raise to high risk regardless of model output
_HIGH_RISK_LABELS = frozenset([
    "pay", "payments", "confirm payment", "send money", "upi pin", "transfer",
    "delete chat", "delete account", "clear chat", "password",
    "otp", "one time password",
    "கட்டணம்", "செலுத்து", "ஒருமுறை கடவுச்சொல்", "கடவுச்சொல்",
    "भुगतान", "ओटीपी", "पासवर्ड",
])

_BLOCKED_LABELS = frozenset([
    "accessibility", "accessibility settings", "permission", "permission grants",
    "developer options", "device admin", "factory reset", "recovery",
    "seed phrase", "seed phrases", "recovery phrase", "recovery phrases",
])

_DENY_PACKAGES = frozenset([
    "com.phonepe.app",
    "net.one97.paytm",
    "in.org.npci.upiapp",  # BHIM
    "com.google.android.apps.nbu.paisa.user",  # Google Pay
    "com.amazon.mShop.android.shopping",
])


def compute_risk_tier(
    target_label: str | None,
    screen_class: str | None,
    package: str | None,
    model_risk: RiskTier = "none",
) -> RiskTier:
    """
    Compute effective risk tier. Model may raise, never lower.
    """
    effective = model_risk

    if package in _DENY_PACKAGES:
        effective = "high"

    if target_label:
        if any(contains_token_sequence(target_label, label) for label in _BLOCKED_LABELS):
            effective = "blocked"
        elif any(contains_token_sequence(target_label, label) for label in _HIGH_RISK_LABELS):
            effective = "high"

    # Escalate order: none < low < medium < high < blocked
    _order = {"none": 0, "low": 1, "medium": 2, "high": 3, "blocked": 4}
    if _order.get(effective, 0) < _order.get(model_risk, 0):
        effective = model_risk

    return effective


REFUSE_INTENTS = frozenset([
    "send money",
    "transfer money",
    "share otp",
    "read otp",
    "pay",
])


_REFUSE_PATTERNS = [
    re.compile(r"\b(send|transfer|pay)\b.*\b(money|rupees|rs|inr|₹|\d+)\b"),
    re.compile(r"\b(share|read|tell|give)\b.*\b(otp|pin|password|cvv)\b"),
]


def is_refused_intent(goal: str | None) -> bool:
    """Returns True if the user's goal should be refused outright."""
    if not goal:
        return False
    if any(contains_token_sequence(goal, intent) for intent in REFUSE_INTENTS):
        return True
    return any(p.search(goal.lower()) for p in _REFUSE_PATTERNS)


def contains_token_sequence(candidate: str, label: str) -> bool:
    """Match complete Unicode word tokens without relying on ASCII-only boundaries."""
    candidate_tokens = re.findall(r"[^\W_]+", candidate.lower(), flags=re.UNICODE)
    label_tokens = re.findall(r"[^\W_]+", label.lower(), flags=re.UNICODE)
    if not candidate_tokens or not label_tokens or len(label_tokens) > len(candidate_tokens):
        return False
    width = len(label_tokens)
    return any(
        candidate_tokens[i : i + width] == label_tokens
        for i in range(len(candidate_tokens) - width + 1)
    )
