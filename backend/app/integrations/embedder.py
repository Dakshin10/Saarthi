"""Swappable embedding provider interface: EmbeddingGemma-300m + LocalHash fallback."""
from __future__ import annotations

import hashlib
import math
import re
from collections.abc import Sequence
from typing import Any, Literal, Protocol

from app.core.config import get_settings
from app.core.logging import get_logger

log = get_logger(__name__)

EmbedderStatus = Literal["ok", "fallback_hash"]


class GroqRateLimitedError(Exception):
    """Raised when Groq returns HTTP 429 / rate limit exceeded (H5)."""


class Embedder(Protocol):
    """Swappable embedding provider contract (EmbeddingGemma CPU or hash fallback)."""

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


class EmbeddingGemmaEmbedder:
    """CPU sentence-transformers loader for google/embeddinggemma-300m (768 dims)."""

    _QUERY_PREFIX = "task: search result | query: "
    _DOC_PREFIX = "title: none | text: "

    def __init__(
        self,
        *,
        model_id: str = "google/embeddinggemma-300m",
        model_name: str = "embeddinggemma-300m",
        dimension: int = 768,
        version: str = "2",
        hf_token: str = "",
    ) -> None:
        self._model_id = model_id
        self._model_name = model_name
        self._dimension = dimension
        self._version = version
        self._hf_token = hf_token.strip()
        self._model: Any = None
        self._load_failed = False

    @property
    def model_name(self) -> str:
        return self._model_name

    @property
    def dimension(self) -> int:
        return self._dimension

    @property
    def version(self) -> str:
        return self._version

    @property
    def is_loaded(self) -> bool:
        return self._model is not None

    def load(self) -> bool:
        if self._model is not None:
            return True
        if self._load_failed:
            return False
        try:
            from sentence_transformers import (
                SentenceTransformer,
            )

            kwargs: dict[str, Any] = {"device": "cpu"}
            if self._hf_token:
                kwargs["token"] = self._hf_token
            self._model = SentenceTransformer(self._model_id, **kwargs)
            return True
        except Exception as exc:
            self._load_failed = True
            log.warning(
                "embeddinggemma_load_failed_using_hash_fallback",
                model_id=self._model_id,
                error=type(exc).__name__,
            )
            return False

    def _format(self, text: str, task_type: str) -> str:
        prefix = self._QUERY_PREFIX if task_type == "RETRIEVAL_QUERY" else self._DOC_PREFIX
        return f"{prefix}{text.strip()}"

    async def embed(
        self,
        text: str,
        *,
        task_type: str = "RETRIEVAL_QUERY",
        timeout_seconds: float | None = None,
    ) -> list[float] | None:
        batch = await self.embed_batch([text], task_type=task_type, timeout_seconds=timeout_seconds)
        return batch[0] if batch else None

    async def embed_batch(
        self,
        texts: Sequence[str],
        *,
        task_type: str = "RETRIEVAL_DOCUMENT",
        timeout_seconds: float | None = None,
    ) -> list[list[float] | None]:
        _ = timeout_seconds
        if not self.load():
            return [None for _ in texts]
        indexed = [(i, t.strip()) for i, t in enumerate(texts) if t.strip()]
        if not indexed:
            return [None for _ in texts]
        prompts = [self._format(t, task_type) for _, t in indexed]
        encoded = self._model.encode(prompts, normalize_embeddings=True)
        out: list[list[float] | None] = [None for _ in texts]
        for pos, (orig_idx, _) in enumerate(indexed):
            vec = [float(x) for x in encoded[pos]][: self._dimension]
            out[orig_idx] = _l2_normalize(vec)
        return out


class FallbackEmbedder:
    """Uses EmbeddingGemma when loaded cleanly, else falls back automatically to LocalHash."""

    def __init__(
        self,
        *,
        primary: EmbeddingGemmaEmbedder,
        fallback: LocalHashEmbedder,
        allow_load: bool = True,
    ) -> None:
        self._primary = primary
        self._fallback = fallback
        self._allow_load = allow_load
        self._using_fallback = not allow_load

    @property
    def status(self) -> EmbedderStatus:
        return "ok" if (self._primary.is_loaded and not self._using_fallback) else "fallback_hash"

    @property
    def model_name(self) -> str:
        return self._primary.model_name if self.status == "ok" else self._fallback.model_name

    @property
    def dimension(self) -> int:
        return self._primary.dimension

    @property
    def version(self) -> str:
        return self._primary.version if self.status == "ok" else self._fallback.version

    def warm(self) -> EmbedderStatus:
        if not self._allow_load:
            self._using_fallback = True
            return "fallback_hash"
        loaded = self._primary.load()
        self._using_fallback = not loaded
        return self.status

    async def embed(
        self,
        text: str,
        *,
        task_type: str = "RETRIEVAL_QUERY",
        timeout_seconds: float | None = None,
    ) -> list[float] | None:
        batch = await self.embed_batch(
            [text], task_type=task_type, timeout_seconds=timeout_seconds
        )
        return batch[0] if batch else None

    async def embed_batch(
        self,
        texts: Sequence[str],
        *,
        task_type: str = "RETRIEVAL_DOCUMENT",
        timeout_seconds: float | None = None,
    ) -> list[list[float] | None]:
        if not self._using_fallback and self._allow_load:
            vecs = await self._primary.embed_batch(
                texts, task_type=task_type, timeout_seconds=timeout_seconds
            )
            if any(v is not None for v in vecs) or all(not t.strip() for t in texts):
                return vecs
            self._using_fallback = True
        return await self._fallback.embed_batch(
            texts, task_type=task_type, timeout_seconds=timeout_seconds
        )


_override_embedder: Embedder | None = None
_cached_embedder: FallbackEmbedder | None = None
_cached_key: tuple[str, str, int, str, str, str] | None = None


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
        settings.embedding_hf_model_id,
        settings.embedding_dim,
        settings.embedding_version,
        settings.hf_token,
        settings.app_env,
    )
    if _cached_embedder is None or _cached_key != key:
        use_gemma = (
            "gemma" in settings.embedding_model.lower()
            and settings.app_env != "test"
        )
        primary = EmbeddingGemmaEmbedder(
            model_id=settings.embedding_hf_model_id,
            model_name=settings.embedding_model,
            dimension=settings.embedding_dim,
            version=settings.embedding_version,
            hf_token=settings.hf_token,
        )
        fallback = LocalHashEmbedder(
            model_name="local-hash-v1",
            dimension=settings.embedding_dim,
            version=settings.embedding_version,
        )
        _cached_embedder = FallbackEmbedder(
            primary=primary,
            fallback=fallback,
            allow_load=use_gemma,
        )
        _cached_key = key
    return _cached_embedder


def get_embedder_status() -> EmbedderStatus:
    emb = get_embedder()
    if isinstance(emb, FallbackEmbedder):
        return emb.status
    return "ok"


def warm_embedder() -> EmbedderStatus:
    emb = get_embedder()
    if isinstance(emb, FallbackEmbedder):
        return emb.warm()
    return "ok"
