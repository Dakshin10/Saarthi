"""Gemini integration — structured output and embedding helpers."""
from __future__ import annotations

import asyncio
import json
from collections.abc import Sequence
from typing import Any, cast

from app.core.config import get_settings
from app.core.logging import get_logger
from app.integrations.embedder import (
    GeminiRateLimitedError as GeminiRateLimitedError,
)
from app.integrations.embedder import get_embedder

log = get_logger(__name__)


async def call_gemini_structured(
    prompt: str,
    response_schema: dict[str, Any],
    timeout_seconds: float | None = None,
) -> dict[str, Any] | None:
    """
    Call Gemini Flash with structured JSON output.
    Returns parsed dict or None on failure.
    Raises GeminiRateLimitedError on 429 so caller can engage fast-path-only mode (H5).
    """
    settings = get_settings()
    if timeout_seconds is None:
        timeout_seconds = settings.gemini_plan_timeout_seconds

    try:
        from google import genai
        from google.genai import types

        client = genai.Client(api_key=settings.gemini_api_key)

        async def _call() -> dict[str, Any] | None:
            response = await asyncio.to_thread(
                client.models.generate_content,
                model=settings.gemini_model,
                contents=prompt,
                config=types.GenerateContentConfig(
                    temperature=settings.gemini_temperature,
                    response_mime_type="application/json",
                ),
            )
            text = str(response.text)
            try:
                return cast(dict[str, Any], json.loads(text))
            except json.JSONDecodeError as e:
                log.warning("gemini_invalid_json", error=str(e))
                retry_prompt = (
                    f"{prompt}\n\nYour previous response was not valid JSON. "
                    f"Error: {e}. Please respond with valid JSON only."
                )
                retry_resp = await asyncio.to_thread(
                    client.models.generate_content,
                    model=settings.gemini_model,
                    contents=retry_prompt,
                    config=types.GenerateContentConfig(
                        temperature=settings.gemini_temperature,
                        response_mime_type="application/json",
                    ),
                )
                return cast(dict[str, Any], json.loads(str(retry_resp.text)))

        return await asyncio.wait_for(_call(), timeout=timeout_seconds)

    except TimeoutError:
        log.warning("gemini_timeout", timeout_seconds=timeout_seconds)
        return None
    except Exception as exc:
        msg = str(exc).lower()
        if "429" in msg or "resourceexhausted" in msg or "quota" in msg:
            log.warning("gemini_rate_limited")
            raise GeminiRateLimitedError("Gemini 429") from exc
        log.error("gemini_error", error_type=type(exc).__name__)
        return None


async def embed_text(
    text: str,
    *,
    task_type: str = "RETRIEVAL_QUERY",
    timeout_seconds: float | None = None,
) -> list[float] | None:
    """
    Generate an embedding using the configured Embedder (default: gemini-embedding-2).
    Raises GeminiRateLimitedError on HTTP 429 / Quota errors identically to call_gemini_structured.
    Returns None on blank input, timeout, or non-429 failure.
    """
    return await get_embedder().embed(
        text, task_type=task_type, timeout_seconds=timeout_seconds
    )


async def embed_texts(
    texts: Sequence[str],
    *,
    task_type: str = "RETRIEVAL_DOCUMENT",
    timeout_seconds: float | None = None,
) -> list[list[float] | None]:
    """Generate a batch of embeddings using the configured Embedder."""
    return await get_embedder().embed_batch(
        texts, task_type=task_type, timeout_seconds=timeout_seconds
    )
