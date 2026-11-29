"""Provider-agnostic LLMClient protocol."""
from __future__ import annotations

from typing import Any, Protocol

from app.llm.types import LlmHealthState, LlmTier, ReasoningEffort


class LLMClient(Protocol):
    """Unified interface for fast/reasoning structured JSON, text, and vision inference."""

    async def structured(
        self,
        prompt: str,
        response_schema: dict[str, Any],
        *,
        tier: LlmTier = "fast",
        timeout_seconds: float | None = None,
        reasoning_effort: ReasoningEffort | None = None,
        system_prefix: str | None = None,
        schema_name: str = "response",
    ) -> dict[str, Any] | None: ...

    async def text(
        self,
        prompt: str,
        *,
        tier: LlmTier = "fast",
        timeout_seconds: float | None = None,
        temperature: float = 0.2,
        reasoning_effort: ReasoningEffort | None = None,
        system_prefix: str | None = None,
    ) -> str: ...

    async def vision(
        self,
        prompt: str,
        image_bytes: bytes,
        mark_to_element_id: dict[int, str],
        *,
        timeout_seconds: float | None = None,
        system_prefix: str | None = None,
    ) -> dict[str, Any] | None: ...

    async def validate_models(self) -> LlmHealthState: ...

    def health_state(self) -> LlmHealthState: ...
