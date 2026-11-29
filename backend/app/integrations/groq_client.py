"""Groq API integration — structured JSON, text planning, vision, and embedding helpers."""
from __future__ import annotations

import base64
import json
from collections.abc import Sequence
from typing import Any, cast

import httpx

from app.core.config import get_settings
from app.core.logging import get_logger
from app.integrations.embedder import (
    GroqRateLimitedError as GroqRateLimitedError,
)
from app.integrations.embedder import _is_rate_limit_error, get_embedder

log = get_logger(__name__)


def _strip_json_fences(raw_text: str) -> str:
    text = raw_text.strip()
    if text.startswith("```"):
        lines = text.splitlines()
        if lines and lines[0].startswith("```"):
            lines = lines[1:]
        if lines and lines[-1].strip() == "```":
            lines = lines[:-1]
        text = "\n".join(lines).strip()
    return text


def _has_usable_groq_key(api_key: str) -> bool:
    clean = (api_key or "").strip()
    return bool(clean) and clean not in ("dev-placeholder", "ci-placeholder")


async def _post_groq_chat(
    *,
    api_key: str,
    base_url: str,
    payload: dict[str, Any],
    timeout_seconds: float,
) -> str:
    url = f"{base_url.rstrip('/')}/chat/completions"
    headers = {
        "Authorization": f"Bearer {api_key}",
        "Content-Type": "application/json",
    }
    async with httpx.AsyncClient(timeout=timeout_seconds) as client:
        resp = await client.post(url, headers=headers, json=payload)
    if resp.status_code == 429:
        raise GroqRateLimitedError("Groq 429")
    resp.raise_for_status()
    data = resp.json()
    choices = data.get("choices") or []
    if not choices:
        return ""
    message = choices[0].get("message") or {}
    content = message.get("content")
    if isinstance(content, str):
        return content.strip()
    if isinstance(content, list):
        parts = [str(p.get("text", "")) for p in content if isinstance(p, dict)]
        return "".join(parts).strip()
    return ""


async def call_groq_structured(
    prompt: str,
    response_schema: dict[str, Any],
    timeout_seconds: float | None = None,
    *,
    model: str | None = None,
) -> dict[str, Any] | None:
    """
    Call Groq Chat Completions API with structured JSON output.
    Returns parsed dict or None on failure / unconfigured key.
    Raises GroqRateLimitedError on 429 so caller can engage fast-path-only mode (H5).
    """
    settings = get_settings()
    if not _has_usable_groq_key(settings.groq_api_key):
        return None
    if timeout_seconds is None:
        timeout_seconds = settings.groq_plan_timeout_seconds

    chosen_model = model or settings.groq_model
    schema_hint = json.dumps(response_schema, separators=(",", ":"))
    system_prompt = (
        "Respond with a single valid JSON object matching this schema. "
        "Do not wrap in markdown fences or add extra commentary.\n"
        f"Schema: {schema_hint}"
    )

    try:
        raw_text = await _post_groq_chat(
            api_key=settings.groq_api_key,
            base_url=settings.groq_base_url,
            timeout_seconds=timeout_seconds,
            payload={
                "model": chosen_model,
                "temperature": settings.groq_temperature,
                "response_format": {"type": "json_object"},
                "messages": [
                    {"role": "system", "content": system_prompt},
                    {"role": "user", "content": prompt},
                ],
            },
        )
        if not raw_text:
            return None
        try:
            parsed = json.loads(_strip_json_fences(raw_text))
            return cast(dict[str, Any], parsed) if isinstance(parsed, dict) else None
        except json.JSONDecodeError as e:
            log.warning("groq_invalid_json", error=str(e))
            retry_prompt = (
                f"{prompt}\n\nYour previous response was not valid JSON. "
                f"Error: {e}. Please respond with valid JSON only."
            )
            retry_text = await _post_groq_chat(
                api_key=settings.groq_api_key,
                base_url=settings.groq_base_url,
                timeout_seconds=timeout_seconds,
                payload={
                    "model": chosen_model,
                    "temperature": settings.groq_temperature,
                    "response_format": {"type": "json_object"},
                    "messages": [
                        {"role": "system", "content": system_prompt},
                        {"role": "user", "content": retry_prompt},
                    ],
                },
            )
            if not retry_text:
                return None
            parsed_retry = json.loads(_strip_json_fences(retry_text))
            return cast(dict[str, Any], parsed_retry) if isinstance(parsed_retry, dict) else None

    except GroqRateLimitedError:
        log.warning("groq_rate_limited")
        raise
    except httpx.TimeoutException:
        log.warning("groq_timeout", timeout_seconds=timeout_seconds)
        return None
    except Exception as exc:
        if _is_rate_limit_error(exc):
            log.warning("groq_rate_limited")
            raise GroqRateLimitedError("Groq 429") from exc
        log.error("groq_error", error_type=type(exc).__name__)
        return None


async def call_groq_text(
    prompt: str,
    timeout_seconds: float | None = None,
    *,
    model: str | None = None,
    temperature: float = 0.2,
) -> str:
    """Call Groq Chat Completions API for concise plain-text step lists."""
    settings = get_settings()
    if not _has_usable_groq_key(settings.groq_api_key):
        return ""
    timeout = timeout_seconds or settings.groq_resolve_timeout_seconds
    try:
        return await _post_groq_chat(
            api_key=settings.groq_api_key,
            base_url=settings.groq_base_url,
            timeout_seconds=timeout,
            payload={
                "model": model or settings.groq_model,
                "temperature": temperature,
                "messages": [{"role": "user", "content": prompt}],
            },
        )
    except GroqRateLimitedError:
        log.warning("groq_text_rate_limited")
        return ""
    except Exception as exc:
        if _is_rate_limit_error(exc):
            log.warning("groq_text_rate_limited")
            return ""
        log.warning("groq_text_failed", error=type(exc).__name__)
        return ""


async def call_vision_groq(
    prompt: str,
    image_bytes: bytes,
    mark_to_element_id: dict[int, str],
    timeout_seconds: float | None = None,
) -> dict[str, Any] | None:
    """Call Groq multimodal vision model with a blurred, numbered screenshot."""
    settings = get_settings()
    if not _has_usable_groq_key(settings.groq_api_key) or not image_bytes:
        return None
    timeout = timeout_seconds or settings.groq_resolve_timeout_seconds
    image_b64 = base64.b64encode(image_bytes).decode("ascii")
    try:
        raw_text = await _post_groq_chat(
            api_key=settings.groq_api_key,
            base_url=settings.groq_base_url,
            timeout_seconds=timeout,
            payload={
                "model": settings.groq_vision_model,
                "temperature": settings.groq_temperature,
                "response_format": {"type": "json_object"},
                "messages": [
                    {
                        "role": "user",
                        "content": [
                            {"type": "text", "text": prompt},
                            {
                                "type": "image_url",
                                "image_url": {
                                    "url": f"data:image/jpeg;base64,{image_b64}",
                                },
                            },
                        ],
                    }
                ],
            },
        )
        if not raw_text:
            return None
        parsed = json.loads(_strip_json_fences(raw_text))
        if isinstance(parsed, dict) and "mark_number" in parsed and "element_id" not in parsed:
            mark = parsed.pop("mark_number")
            if isinstance(mark, int) and mark in mark_to_element_id:
                parsed["element_id"] = mark_to_element_id[mark]
        return cast(dict[str, Any], parsed) if isinstance(parsed, dict) else None
    except GroqRateLimitedError:
        log.warning("groq_vision_rate_limited")
        raise
    except Exception as exc:
        if _is_rate_limit_error(exc):
            log.warning("groq_vision_rate_limited")
            raise GroqRateLimitedError("Groq 429") from exc
        log.warning("vision_fallback_call_failed", error=type(exc).__name__)
        return None


async def embed_text(
    text: str,
    *,
    task_type: str = "RETRIEVAL_QUERY",
    timeout_seconds: float | None = None,
) -> list[float] | None:
    """Generate a normalized embedding using the active local Embedder."""
    return await get_embedder().embed(
        text, task_type=task_type, timeout_seconds=timeout_seconds
    )


async def embed_texts(
    texts: Sequence[str],
    *,
    task_type: str = "RETRIEVAL_DOCUMENT",
    timeout_seconds: float | None = None,
) -> list[list[float] | None]:
    """Generate a batch of normalized embeddings using the active local Embedder."""
    return await get_embedder().embed_batch(
        texts, task_type=task_type, timeout_seconds=timeout_seconds
    )
