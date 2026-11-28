"""Gemini integration — structured output via google-generativeai."""
from __future__ import annotations

import asyncio
import json
from typing import Any, cast

from app.core.config import get_settings
from app.core.logging import get_logger

log = get_logger(__name__)


class GeminiRateLimitedError(Exception):
    """Raised when Gemini returns HTTP 429 / ResourceExhausted (H5)."""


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
        import google.generativeai as genai

        genai.configure(api_key=settings.gemini_api_key)  # type: ignore[attr-defined]
        model = genai.GenerativeModel(  # type: ignore[attr-defined]
            settings.gemini_model,
            generation_config=genai.GenerationConfig(  # type: ignore[attr-defined]
                temperature=settings.gemini_temperature,
                response_mime_type="application/json",
            ),
        )

        async def _call() -> dict[str, Any] | None:
            response = await asyncio.to_thread(model.generate_content, prompt)
            text = str(response.text)
            try:
                return cast(dict[str, Any], json.loads(text))
            except json.JSONDecodeError as e:
                log.warning("gemini_invalid_json", error=str(e))
                retry_prompt = (
                    f"{prompt}\n\nYour previous response was not valid JSON. "
                    f"Error: {e}. Please respond with valid JSON only."
                )
                retry_resp = await asyncio.to_thread(model.generate_content, retry_prompt)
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
    Generate a 768-dim embedding using Google Gemini embeddings.
    Raises GeminiRateLimitedError on HTTP 429 / Quota errors identically to call_gemini_structured.
    Returns None on blank input, timeout, or non-429 failure.
    """
    clean = text.strip()
    if not clean:
        return None
    settings = get_settings()
    if timeout_seconds is None:
        timeout_seconds = settings.gemini_resolve_timeout_seconds

    try:
        import google.generativeai as genai

        genai.configure(api_key=settings.gemini_api_key)  # type: ignore[attr-defined]

        async def _call() -> list[float] | None:
            res = await asyncio.to_thread(
                genai.embed_content,  # type: ignore[attr-defined]
                model="models/text-embedding-004",
                content=clean,
                task_type=task_type,
            )
            vec: Any = (
                res.get("embedding")
                if isinstance(res, dict)
                else getattr(res, "embedding", None)
            )
            if not vec:
                return None
            return [float(x) for x in vec]

        return await asyncio.wait_for(_call(), timeout=timeout_seconds)

    except TimeoutError:
        log.warning("gemini_embed_timeout", timeout_seconds=timeout_seconds)
        return None
    except Exception as exc:
        msg = str(exc).lower()
        if "429" in msg or "resourceexhausted" in msg or "quota" in msg:
            log.warning("gemini_rate_limited")
            raise GeminiRateLimitedError("Gemini 429") from exc
        log.error("gemini_embed_error", error_type=type(exc).__name__)
        return None
