"""Groq implementation of LLMClient with model validation, strict schemas, and caching."""
from __future__ import annotations

import base64
import json
import time
from typing import Any, cast

import httpx

from app.core.config import get_settings
from app.core.logging import get_logger
from app.integrations.embedder import GroqRateLimitedError, _is_rate_limit_error
from app.llm.schemas import to_strict_json_schema
from app.llm.types import LlmHealthState, LlmTier, ReasoningEffort

log = get_logger(__name__)

_DEFAULT_SYSTEM_PREFIX = (
    "You are Saarthi AI. Respond strictly according to the requested format and rules."
)


def strip_json_fences(raw_text: str) -> str:
    text = raw_text.strip()
    if text.startswith("```"):
        lines = text.splitlines()
        if lines and lines[0].startswith("```"):
            lines = lines[1:]
        if lines and lines[-1].strip() == "```":
            lines = lines[:-1]
        text = "\n".join(lines).strip()
    return text


def has_usable_groq_key(api_key: str) -> bool:
    clean = (api_key or "").strip()
    return bool(clean) and clean not in ("dev-placeholder", "ci-placeholder")


def _parse_csv_models(raw: str) -> list[str]:
    return [m.strip() for m in raw.split(",") if m.strip()]


class GroqLLMClient:
    """Groq OpenAI-compatible REST client with tiers, strict schemas, and validation."""

    def __init__(self) -> None:
        self._health: LlmHealthState | None = None

    def _default_health_from_settings(self) -> LlmHealthState:
        settings = get_settings()
        if not has_usable_groq_key(settings.groq_api_key):
            return LlmHealthState(
                status="missing_key",
                active_models={
                    "fast": settings.llm_fast_model,
                    "reasoning": settings.llm_reasoning_model,
                    "vision": None,
                },
                vision_enabled=False,
            )
        return LlmHealthState(
            status="ok",
            active_models={
                "fast": settings.llm_fast_model,
                "reasoning": settings.llm_reasoning_model,
                "vision": settings.llm_vision_model or None,
            },
            vision_enabled=bool(settings.llm_vision_model),
        )

    def health_state(self) -> LlmHealthState:
        settings = get_settings()
        if not has_usable_groq_key(settings.groq_api_key):
            return LlmHealthState(
                status="missing_key",
                active_models={
                    "fast": settings.llm_fast_model,
                    "reasoning": settings.llm_reasoning_model,
                    "vision": None,
                },
                vision_enabled=False,
                last_checked_at=self._health.last_checked_at if self._health else None,
            )
        if self._health is None:
            return self._default_health_from_settings()
        return self._health

    @staticmethod
    def _pick_model(
        primary: str,
        fallbacks: list[str],
        available: set[str],
    ) -> str | None:
        for cand in [primary, *fallbacks]:
            if cand and cand in available:
                return cand
        return None

    async def validate_models(self) -> LlmHealthState:
        settings = get_settings()
        if not has_usable_groq_key(settings.groq_api_key):
            self._health = self._default_health_from_settings()
            return self._health

        url = f"{settings.groq_base_url.rstrip('/')}/models"
        headers = {"Authorization": f"Bearer {settings.groq_api_key}"}
        try:
            async with httpx.AsyncClient(timeout=3.0) as client:
                resp = await client.get(url, headers=headers)
            if resp.status_code == 429:
                self._health = LlmHealthState(
                    status="rate_limited",
                    active_models=self._default_health_from_settings().active_models,
                    vision_enabled=bool(settings.llm_vision_model),
                    last_checked_at=time.time(),
                )
                return self._health
            if resp.status_code in (401, 403):
                self._health = LlmHealthState(
                    status="missing_key",
                    active_models={"fast": None, "reasoning": None, "vision": None},
                    vision_enabled=False,
                    last_checked_at=time.time(),
                )
                return self._health
            resp.raise_for_status()
            data = resp.json()
            ids = sorted(
                {
                    str(m.get("id", "")).strip()
                    for m in (data.get("data") or [])
                    if isinstance(m, dict) and str(m.get("id", "")).strip()
                }
            )
            avail_set = set(ids)
            fast = self._pick_model(
                settings.llm_fast_model,
                _parse_csv_models(settings.llm_fast_fallbacks),
                avail_set,
            )
            reasoning = self._pick_model(
                settings.llm_reasoning_model,
                _parse_csv_models(settings.llm_reasoning_fallbacks),
                avail_set,
            )
            vision = self._pick_model(
                settings.llm_vision_model,
                _parse_csv_models(settings.llm_vision_fallbacks),
                avail_set,
            )
            core_ok = fast is not None and reasoning is not None
            self._health = LlmHealthState(
                status="ok" if core_ok else "model_unavailable",
                active_models={"fast": fast, "reasoning": reasoning, "vision": vision},
                vision_enabled=vision is not None,
                available_models=ids,
                last_checked_at=time.time(),
            )
            if not vision:
                log.warning("groq_vision_model_unavailable", configured=settings.llm_vision_model)
            return self._health
        except Exception as exc:
            log.warning("groq_models_validation_failed", error=type(exc).__name__)
            self._health = LlmHealthState(
                status="down",
                active_models=self._default_health_from_settings().active_models,
                vision_enabled=bool(settings.llm_vision_model),
                last_checked_at=time.time(),
            )
            return self._health

    def _model_for_tier(self, tier: LlmTier) -> str | None:
        settings = get_settings()
        if self._health is not None and self._health.active_models.get(tier):
            return self._health.active_models[tier]
        if tier == "fast":
            return settings.llm_fast_model
        if tier == "reasoning":
            return settings.llm_reasoning_model
        if tier == "vision":
            if self._health is not None and not self._health.vision_enabled:
                return None
            return settings.llm_vision_model or None
        return settings.llm_fast_model

    @staticmethod
    def _supports_strict_schema(model_id: str) -> bool:
        low = model_id.lower()
        return low.startswith("openai/gpt-oss") or "gpt-oss" in low

    @staticmethod
    def _supports_reasoning_effort(model_id: str) -> bool:
        low = model_id.lower()
        return "gpt-oss" in low or low.startswith("qwen/")

    async def _post_chat(
        self,
        *,
        payload: dict[str, Any],
        timeout_seconds: float,
    ) -> str:
        settings = get_settings()
        url = f"{settings.groq_base_url.rstrip('/')}/chat/completions"
        headers = {
            "Authorization": f"Bearer {settings.groq_api_key}",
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
    ) -> dict[str, Any] | None:
        settings = get_settings()
        if not has_usable_groq_key(settings.groq_api_key):
            return None
        model_id = self._model_for_tier(tier)
        if not model_id:
            return None

        timeout = timeout_seconds or (
            settings.llm_intent_timeout_seconds
            if tier == "fast"
            else settings.llm_plan_timeout_seconds
        )
        effort = reasoning_effort or ("low" if tier == "fast" else "medium")
        use_strict = self._supports_strict_schema(model_id)

        static_prefix = (system_prefix or _DEFAULT_SYSTEM_PREFIX).strip()
        if use_strict:
            strict_schema = to_strict_json_schema(response_schema)
            resp_format: dict[str, Any] = {
                "type": "json_schema",
                "json_schema": {
                    "name": schema_name,
                    "strict": True,
                    "schema": strict_schema,
                },
            }
            system_content = static_prefix
        else:
            schema_compact = json.dumps(response_schema, separators=(",", ":"))
            resp_format = {"type": "json_object"}
            system_content = (
                f"{static_prefix}\n\n"
                "Respond with a single valid JSON object matching this schema:\n"
                f"{schema_compact}"
            )

        payload: dict[str, Any] = {
            "model": model_id,
            "temperature": settings.groq_temperature,
            "response_format": resp_format,
            "messages": [
                {"role": "system", "content": system_content},
                {"role": "user", "content": prompt},
            ],
        }
        if self._supports_reasoning_effort(model_id):
            payload["reasoning_effort"] = effort
            payload["include_reasoning"] = False

        try:
            try:
                raw_text = await self._post_chat(payload=payload, timeout_seconds=timeout)
            except httpx.HTTPStatusError as http_exc:
                # Fallback gracefully to json_object if model rejected strict json_schema (HTTP 400)
                if use_strict and http_exc.response.status_code == 400:
                    schema_compact = json.dumps(response_schema, separators=(",", ":"))
                    fallback_system = (
                        f"{static_prefix}\n\n"
                        "Respond with a single valid JSON object matching this schema:\n"
                        f"{schema_compact}"
                    )
                    payload["response_format"] = {"type": "json_object"}
                    payload["messages"] = [
                        {"role": "system", "content": fallback_system},
                        {"role": "user", "content": prompt},
                    ]
                    raw_text = await self._post_chat(payload=payload, timeout_seconds=timeout)
                else:
                    raise

            if not raw_text:
                return None
            try:
                parsed = json.loads(strip_json_fences(raw_text))
                return cast(dict[str, Any], parsed) if isinstance(parsed, dict) else None
            except json.JSONDecodeError as e:
                log.warning("groq_invalid_json", error=str(e), model=model_id)
                retry_payload = dict(payload)
                retry_payload["response_format"] = {"type": "json_object"}
                retry_payload["messages"] = [
                    {"role": "system", "content": system_content},
                    {
                        "role": "user",
                        "content": (
                            f"{prompt}\n\nYour previous response was not valid JSON. "
                            f"Error: {e}. Please respond with valid JSON only."
                        ),
                    },
                ]
                retry_text = await self._post_chat(payload=retry_payload, timeout_seconds=timeout)
                if not retry_text:
                    return None
                parsed_retry = json.loads(strip_json_fences(retry_text))
                return (
                    cast(dict[str, Any], parsed_retry) if isinstance(parsed_retry, dict) else None
                )
        except GroqRateLimitedError:
            log.warning("groq_rate_limited", model=model_id)
            raise
        except httpx.TimeoutException:
            log.warning("groq_timeout", timeout_seconds=timeout, model=model_id)
            return None
        except Exception as exc:
            if _is_rate_limit_error(exc):
                log.warning("groq_rate_limited", model=model_id)
                raise GroqRateLimitedError("Groq 429") from exc
            log.error("groq_error", error_type=type(exc).__name__, model=model_id)
            return None

    async def text(
        self,
        prompt: str,
        *,
        tier: LlmTier = "fast",
        timeout_seconds: float | None = None,
        temperature: float = 0.2,
        reasoning_effort: ReasoningEffort | None = None,
        system_prefix: str | None = None,
    ) -> str:
        settings = get_settings()
        if not has_usable_groq_key(settings.groq_api_key):
            return ""
        model_id = self._model_for_tier(tier)
        if not model_id:
            return ""
        timeout = timeout_seconds or settings.llm_resolve_timeout_seconds
        messages: list[dict[str, Any]] = []
        if system_prefix:
            messages.append({"role": "system", "content": system_prefix.strip()})
        messages.append({"role": "user", "content": prompt})
        payload: dict[str, Any] = {
            "model": model_id,
            "temperature": temperature,
            "messages": messages,
        }
        if self._supports_reasoning_effort(model_id):
            payload["reasoning_effort"] = reasoning_effort or "low"
            payload["include_reasoning"] = False
        try:
            return await self._post_chat(payload=payload, timeout_seconds=timeout)
        except GroqRateLimitedError:
            log.warning("groq_text_rate_limited", model=model_id)
            return ""
        except Exception as exc:
            if _is_rate_limit_error(exc):
                log.warning("groq_text_rate_limited", model=model_id)
                return ""
            log.warning("groq_text_failed", error=type(exc).__name__, model=model_id)
            return ""

    async def vision(
        self,
        prompt: str,
        image_bytes: bytes,
        mark_to_element_id: dict[int, str],
        *,
        timeout_seconds: float | None = None,
        system_prefix: str | None = None,
    ) -> dict[str, Any] | None:
        settings = get_settings()
        if not has_usable_groq_key(settings.groq_api_key) or not image_bytes:
            return None
        model_id = self._model_for_tier("vision")
        if not model_id:
            return None
        timeout = timeout_seconds or settings.llm_resolve_timeout_seconds
        image_b64 = base64.b64encode(image_bytes).decode("ascii")
        messages: list[dict[str, Any]] = []
        if system_prefix:
            messages.append({"role": "system", "content": system_prefix.strip()})
        messages.append(
            {
                "role": "user",
                "content": [
                    {"type": "text", "text": prompt},
                    {
                        "type": "image_url",
                        "image_url": {"url": f"data:image/jpeg;base64,{image_b64}"},
                    },
                ],
            }
        )
        payload: dict[str, Any] = {
            "model": model_id,
            "temperature": settings.groq_temperature,
            "response_format": {"type": "json_object"},
            "messages": messages,
        }
        try:
            raw_text = await self._post_chat(payload=payload, timeout_seconds=timeout)
            if not raw_text:
                return None
            parsed = json.loads(strip_json_fences(raw_text))
            if isinstance(parsed, dict) and "mark_number" in parsed and "element_id" not in parsed:
                mark = parsed.pop("mark_number")
                if isinstance(mark, int) and mark in mark_to_element_id:
                    parsed["element_id"] = mark_to_element_id[mark]
            return cast(dict[str, Any], parsed) if isinstance(parsed, dict) else None
        except GroqRateLimitedError:
            log.warning("groq_vision_rate_limited", model=model_id)
            raise
        except Exception as exc:
            if _is_rate_limit_error(exc):
                log.warning("groq_vision_rate_limited", model=model_id)
                raise GroqRateLimitedError("Groq 429") from exc
            log.warning("vision_fallback_call_failed", error=type(exc).__name__, model=model_id)
            return None
