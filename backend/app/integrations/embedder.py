"""Swappable embedding provider interface and deterministic local hash embedder."""
from __future__ import annotations

import hashlib
import math
import re
from collections.abc import Sequence
from typing import Protocol

from app.core.config import get_settings


class GroqRateLimitedError(Exception):
    """Raised when Groq returns HTTP 429 / rate limit exceeded (H5)."""


class Embedder(Protocol):
    """Swappable embedding provider contract (cloud or deterministic local)."""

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
    response = getattr(exc, "response", None)
    if getattr(response, "status_code", None) == 429:
        return True
    msg = str(exc).lower()
    return (
        "429" in msg
        or "rate limit" in msg
        or "rate_limit" in msg
        or "too many requests" in msg
        or "quota" in msg
    )


_TOKEN_RE = re.compile(r"[\w\u0900-\u097F\u0B80-\u0BFF]+")


class LocalHashEmbedder:
    """Fast L2-normalized hashing embedder over tokens and character trigrams."""

    def __init__(
        self,
        *,
        model_name: str = "local-hash-v1",
        dimension: int = 768,
        version: str = "1",
    ) -> None:
        self._model_name = model_name
        self._dimension = max(8, dimension)
        self._version = version

    @property
    def model_name(self) -> str:
        return self._model_name

    @property
    def dimension(self) -> int:
        return self._dimension

    @property
    def version(self) -> str:
        return self._version

    def _encode_one(self, text: str) -> list[float] | None:
        clean = text.strip().lower()
        if not clean:
            return None
        vec = [0.0] * self._dimension
        tokens = _TOKEN_RE.findall(clean)
        features: list[tuple[str, float]] = []
        for tok in tokens:
            features.append((f"w:{tok}", 2.0))
            if len(tok) >= 3:
                for i in range(len(tok) - 2):
                    features.append((f"c:{tok[i:i+3]}", 1.0))
        if not features:
            features.append((f"raw:{clean}", 1.0))

        for feat, weight in features:
            digest = hashlib.blake2b(feat.encode("utf-8"), digest_size=8).digest()
            val = int.from_bytes(digest, "little")
            idx = (val >> 1) % self._dimension
            sign = 1.0 if (val & 1) == 0 else -1.0
            vec[idx] += sign * weight
        return _l2_normalize(vec)

    async def embed(
        self,
        text: str,
        *,
        task_type: str = "RETRIEVAL_QUERY",
        timeout_seconds: float | None = None,
    ) -> list[float] | None:
        _ = task_type, timeout_seconds
        return self._encode_one(text)

    async def embed_batch(
        self,
        texts: Sequence[str],
        *,
        task_type: str = "RETRIEVAL_DOCUMENT",
        timeout_seconds: float | None = None,
    ) -> list[list[float] | None]:
        _ = task_type, timeout_seconds
        return [self._encode_one(t) for t in texts]


_override_embedder: Embedder | None = None
_cached_embedder: LocalHashEmbedder | None = None
_cached_key: tuple[str, int, str] | None = None


def set_embedder(embedder: Embedder | None) -> None:
    """Override the process-wide Embedder instance (useful in tests or swaps)."""
    global _override_embedder
    _override_embedder = embedder


def get_embedder() -> Embedder:
    """Return the active Embedder configured from application settings."""
    global _cached_embedder, _cached_key
    if _override_embedder is not None:
        return _override_embedder

    settings = get_settings()
    key = (
        settings.embedding_model,
        settings.embedding_dim,
        settings.embedding_version,
    )
    if _cached_embedder is None or _cached_key != key:
        _cached_embedder = LocalHashEmbedder(
            model_name=settings.embedding_model,
            dimension=settings.embedding_dim,
            version=settings.embedding_version,
        )
        _cached_key = key
    return _cached_embedder
