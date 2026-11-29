"""Swappable embedding provider interface and Google Gemini Embedding 2 client."""
from __future__ import annotations

import asyncio
import math
from collections.abc import Sequence
from typing import Any, Protocol

from app.core.config import get_settings
from app.core.logging import get_logger

log = get_logger(__name__)


class GeminiRateLimitedError(Exception):
    """Raised when Gemini returns HTTP 429 / ResourceExhausted (H5)."""


class Embedder(Protocol):
    """Swappable embedding provider contract (cloud now, on-device later)."""

    @property
    def model_name(self) -> str: ...

    @property
    def dimension(self) -> int: ...

    @property
    def version(self) -> str: ...

    async def embed(
        self,
        text: str,
        *,
        task_type: str = "RETRIEVAL_QUERY",
        timeout_seconds: float | None = None,
    ) -> list[float] | None: ...

    async def embed_batch(
        self,
        texts: Sequence[str],
        *,
        task_type: str = "RETRIEVAL_DOCUMENT",
        timeout_seconds: float | None = None,
    ) -> list[list[float] | None]: ...


def _l2_normalize(values: Sequence[float]) -> list[float]:
    floats = [float(x) for x in values]
    norm = math.sqrt(sum(v * v for v in floats))
    if norm <= 0.0:
        return floats
    return [v / norm for v in floats]


def _is_rate_limit_error(exc: Exception) -> bool:
    code = getattr(exc, "code", None) or getattr(exc, "status_code", None)
    if code == 429:
        return True
    msg = str(exc).lower()
    return (
        "429" in msg
        or "resourceexhausted" in msg
        or "resource_exhausted" in msg
        or "quota" in msg
    )


class GeminiEmbedder:
    """Google Gemini embeddings client built on the official google-genai SDK."""

    def __init__(
        self,
        *,
        api_key: str,
        model_name: str = "gemini-embedding-2",
        dimension: int = 768,
        version: str = "1",
        timeout_seconds: float = 5.0,
    ) -> None:
        self._api_key = api_key
        self._model_name = model_name
        self._dimension = dimension
        self._version = version
        self._timeout_seconds = timeout_seconds

    @property
    def model_name(self) -> str:
        return self._model_name

    @property
    def dimension(self) -> int:
        return self._dimension

    @property
    def version(self) -> str:
        return self._version

    def _extract_vectors(self, response: Any) -> list[list[float] | None]:
        embeddings = getattr(response, "embeddings", None)
        if embeddings is None and isinstance(response, dict):
            embeddings = response.get("embeddings")
        if not embeddings:
            # Handle singular dict/response shapes safely for mocks
            single = (
                response.get("embedding")
                if isinstance(response, dict)
                else getattr(response, "embedding", None)
            )
            if single is not None:
                embeddings = [single]
        if not embeddings:
            return []

        vectors: list[list[float] | None] = []
        for item in embeddings:
            raw = (
                item.get("values")
                if isinstance(item, dict)
                else getattr(item, "values", item)
            )
            if not raw:
                vectors.append(None)
                continue
            floats = [float(x) for x in raw][: self._dimension]
            vectors.append(_l2_normalize(floats) if floats else None)
        return vectors

    async def embed(
        self,
        text: str,
        *,
        task_type: str = "RETRIEVAL_QUERY",
        timeout_seconds: float | None = None,
    ) -> list[float] | None:
        clean = text.strip()
        if not clean:
            return None
        batch = await self.embed_batch(
            [clean], task_type=task_type, timeout_seconds=timeout_seconds
        )
        return batch[0] if batch else None

    async def embed_batch(
        self,
        texts: Sequence[str],
        *,
        task_type: str = "RETRIEVAL_DOCUMENT",
        timeout_seconds: float | None = None,
    ) -> list[list[float] | None]:
        indexed_clean = [
            (idx, t.strip()) for idx, t in enumerate(texts) if t.strip()
        ]
        if not indexed_clean:
            return [None for _ in texts]

        timeout = (
            timeout_seconds
            if timeout_seconds is not None
            else self._timeout_seconds
        )

        try:
            from google import genai
            from google.genai import types

            client = genai.Client(api_key=self._api_key)
            cfg = types.EmbedContentConfig(
                task_type=task_type,
                output_dimensionality=self._dimension,
            )
            if len(indexed_clean) == 1:
                contents: Any = indexed_clean[0][1]
            else:
                # Wrap each item in UserContent so google-genai keeps batch items separate.
                contents = [
                    types.UserContent(parts=[types.Part.from_text(text=txt)])
                    for _, txt in indexed_clean
                ]

            async def _call() -> list[list[float] | None]:
                res = await asyncio.to_thread(
                    client.models.embed_content,
                    model=self._model_name,
                    contents=contents,
                    config=cfg,
                )
                return self._extract_vectors(res)

            raw_vecs = await asyncio.wait_for(_call(), timeout=timeout)
            out: list[list[float] | None] = [None for _ in texts]
            for pos, (orig_idx, _) in enumerate(indexed_clean):
                if pos < len(raw_vecs):
                    out[orig_idx] = raw_vecs[pos]
            return out

        except TimeoutError:
            log.warning("gemini_embed_timeout", timeout_seconds=timeout)
            return [None for _ in texts]
        except Exception as exc:
            if _is_rate_limit_error(exc):
                log.warning("gemini_rate_limited")
                raise GeminiRateLimitedError("Gemini 429") from exc
            log.error("gemini_embed_error", error_type=type(exc).__name__)
            return [None for _ in texts]


_override_embedder: Embedder | None = None
_cached_embedder: GeminiEmbedder | None = None
_cached_key: tuple[str, str, int, str, float] | None = None


def set_embedder(embedder: Embedder | None) -> None:
    """Override the process-wide Embedder instance (useful in tests or local swaps)."""
    global _override_embedder
    _override_embedder = embedder


def get_embedder() -> Embedder:
    """Return the active Embedder configured from application settings."""
    global _cached_embedder, _cached_key
    if _override_embedder is not None:
        return _override_embedder

    settings = get_settings()
    key = (
        settings.gemini_api_key,
        settings.embedding_model,
        settings.embedding_dim,
        settings.embedding_version,
        settings.embedding_timeout_seconds,
    )
    if _cached_embedder is None or _cached_key != key:
        _cached_embedder = GeminiEmbedder(
            api_key=settings.gemini_api_key,
            model_name=settings.embedding_model,
            dimension=settings.embedding_dim,
            version=settings.embedding_version,
            timeout_seconds=settings.embedding_timeout_seconds,
        )
        _cached_key = key
    return _cached_embedder
