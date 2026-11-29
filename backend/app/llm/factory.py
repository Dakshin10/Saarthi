"""Process-wide factory for the active LLMClient."""
from __future__ import annotations

from app.core.config import get_settings
from app.llm.client import LLMClient
from app.llm.groq import GroqLLMClient

_override_client: LLMClient | None = None
_cached_client: GroqLLMClient | None = None
_cached_key: tuple[str, str, str, str, str] | None = None


def set_llm_client(client: LLMClient | None) -> None:
    """Override the process-wide LLMClient (for tests or alternate providers)."""
    global _override_client
    _override_client = client


def get_llm_client() -> LLMClient:
    """Return the active LLMClient instance configured from application settings."""
    global _cached_client, _cached_key
    if _override_client is not None:
        return _override_client

    settings = get_settings()
    key = (
        settings.groq_api_key,
        settings.groq_base_url,
        settings.llm_fast_model,
        settings.llm_reasoning_model,
        settings.llm_vision_model,
    )
    if _cached_client is None or _cached_key != key:
        _cached_client = GroqLLMClient()
        _cached_key = key
    return _cached_client
