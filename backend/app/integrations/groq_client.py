"""Compatibility adapter delegating structured, text, and vision calls to app.llm."""
from __future__ import annotations

from collections.abc import Sequence
from typing import Any

from app.integrations.embedder import (
    GroqRateLimitedError as GroqRateLimitedError,
)
from app.integrations.embedder import get_embedder
from app.llm.factory import get_llm_client
from app.llm.types import LlmTier, ReasoningEffort


async def call_groq_structured(
    prompt: str,
    response_schema: dict[str, Any],
    timeout_seconds: float | None = None,
    *,
    model: str | None = None,
    tier: LlmTier = "fast",
    reasoning_effort: ReasoningEffort | None = None,
    system_prefix: str | None = None,
    schema_name: str = "response",
) -> dict[str, Any] | None:
    """Delegate structured JSON call to the active LLMClient tier."""
    _ = model
    return await get_llm_client().structured(
        prompt,
        response_schema,
        tier=tier,
        timeout_seconds=timeout_seconds,
        reasoning_effort=reasoning_effort,
        system_prefix=system_prefix,
        schema_name=schema_name,
    )


async def call_groq_text(
    prompt: str,
    timeout_seconds: float | None = None,
    *,
    model: str | None = None,
    temperature: float = 0.2,
    tier: LlmTier = "fast",
    reasoning_effort: ReasoningEffort | None = None,
    system_prefix: str | None = None,
) -> str:
    """Delegate plain-text generation to the active LLMClient tier."""
    _ = model
    return await get_llm_client().text(
        prompt,
        tier=tier,
        timeout_seconds=timeout_seconds,
        temperature=temperature,
        reasoning_effort=reasoning_effort,
        system_prefix=system_prefix,
    )


async def call_vision_groq(
    prompt: str,
    image_bytes: bytes,
    mark_to_element_id: dict[int, str],
    timeout_seconds: float | None = None,
    *,
    system_prefix: str | None = None,
) -> dict[str, Any] | None:
    """Delegate multimodal vision call to the active LLMClient."""
    return await get_llm_client().vision(
        prompt,
        image_bytes,
        mark_to_element_id,
        timeout_seconds=timeout_seconds,
        system_prefix=system_prefix,
    )


async def embed_text(
    text: str,
    *,
    task_type: str = "RETRIEVAL_QUERY",
    timeout_seconds: float | None = None,
) -> list[float] | None:
    """Generate a normalized embedding using the active Embedder."""
    return await get_embedder().embed(
        text, task_type=task_type, timeout_seconds=timeout_seconds
    )


async def embed_texts(
    texts: Sequence[str],
    *,
    task_type: str = "RETRIEVAL_DOCUMENT",
    timeout_seconds: float | None = None,
) -> list[list[float] | None]:
    """Generate a batch of normalized embeddings using the active Embedder."""
    return await get_embedder().embed_batch(
        texts, task_type=task_type, timeout_seconds=timeout_seconds
    )
