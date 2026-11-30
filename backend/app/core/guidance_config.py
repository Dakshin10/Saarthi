"""Centralized tunable constants for Guidance Engine v2 (backend)."""
from __future__ import annotations

from dataclasses import dataclass


@dataclass(frozen=True)
class GuidanceConfig:
    # Signature scoring bands
    signature_match_threshold: float = 0.75
    signature_ambiguous_threshold: float = 0.50

    # Signature scoring weights (must sum cleanly or be normalized)
    weight_window_kind: float = 0.15
    weight_title: float = 0.20
    weight_must_have: float = 0.30
    weight_fingerprint: float = 0.25
    weight_activity_hint: float = 0.10
    penalty_must_not_have: float = 0.40

    # Timing defaults (milliseconds)
    settle_quiet_ms: int = 350
    settle_cap_ms: int = 1500
    slow_ms: int = 3000
    offapp_grace_ms: int = 4000
    idle_1_ms: int = 10_000
    idle_2_ms: int = 25_000

    # Target resolution & hysteresis
    ambiguity_gap: float = 0.08
    max_ancestor_area_ratio: float = 0.60
    wrong_verdict_hysteresis: int = 2
    slow_mode_recovery_threshold: int = 3
    restart_offer_recovery_threshold: int = 5


GUIDANCE_CONFIG = GuidanceConfig()
