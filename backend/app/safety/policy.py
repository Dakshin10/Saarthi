"""Safety policy — risk tier computation and enforcement."""
from __future__ import annotations

import re
from typing import Literal

RiskTier = Literal["none", "low", "medium", "high"]

# Labels / screen classes that always raise to high risk regardless of model output
_HIGH_RISK_LABELS = frozenset([
    "pay", "confirm payment", "send money", "upi pin", "transfer",
    "delete chat", "delete account", "clear chat",
    "otp", "one time password",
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
        lower = target_label.lower()
        if any(h in lower for h in _HIGH_RISK_LABELS):
            effective = "high"

    # Escalate order: none < low < medium < high
    _order = {"none": 0, "low": 1, "medium": 2, "high": 3}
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
    lower = goal.lower()
    if any(r in lower for r in REFUSE_INTENTS):
        return True
    return any(p.search(lower) for p in _REFUSE_PATTERNS)
