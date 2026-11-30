"""Shared types for provider-agnostic LLM calls and model health tracking."""
from __future__ import annotations

from dataclasses import dataclass, field
from typing import Literal

LlmTier = Literal["fast", "reasoning", "vision"]
ReasoningEffort = Literal["low", "medium", "high"]
LlmHealthStatus = Literal["ok", "missing_key", "model_unavailable", "rate_limited", "down"]


@dataclass
class LlmHealthState:
    status: LlmHealthStatus = "missing_key"
    active_models: dict[str, str | None] = field(default_factory=dict)
    vision_enabled: bool = False
    available_models: list[str] = field(default_factory=list)
    last_checked_at: float | None = None
