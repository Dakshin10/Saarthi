"""Redis-backed SessionState store with TTL and screen-diff reconstruction."""
from __future__ import annotations

import time
from typing import Any, Protocol

from app.agent.schemas import Element, ScreenDiff, ScreenSnapshot
from app.agent.state import SessionState
from app.core.config import get_settings
from app.core.logging import get_logger

log = get_logger(__name__)

_KEY_PREFIX = "saarthi:session:"


class SessionStateStore(Protocol):
    """Persistence contract for active SessionState across restarts and reconnects."""

    async def get(self, session_id: str) -> SessionState | None: ...

    async def save(
        self, session_id: str, state: SessionState, *, ttl_seconds: int | None = None
    ) -> None: ...

    async def delete(self, session_id: str) -> None: ...


class InMemorySessionStore:
    """TTL-aware in-memory fallback store used in test environments or when Redis is offline."""

    def __init__(self, ttl_seconds: int = 3600) -> None:
        self._ttl_seconds = ttl_seconds
        self._items: dict[str, tuple[str, float]] = {}

    def _evict_if_expired(self, session_id: str) -> None:
        entry = self._items.get(session_id)
        if entry is not None and entry[1] <= time.monotonic():
            self._items.pop(session_id, None)

    async def get(self, session_id: str) -> SessionState | None:
        self._evict_if_expired(session_id)
        entry = self._items.get(session_id)
        if entry is None:
            return None
        raw, _ = entry
        # Refresh sliding TTL on active read
        self._items[session_id] = (raw, time.monotonic() + self._ttl_seconds)
        return SessionState.model_validate_json(raw)

    async def save(
        self, session_id: str, state: SessionState, *, ttl_seconds: int | None = None
    ) -> None:
        ttl = ttl_seconds if ttl_seconds is not None else self._ttl_seconds
        self._items[session_id] = (state.model_dump_json(), time.monotonic() + max(1, ttl))

    async def delete(self, session_id: str) -> None:
        self._items.pop(session_id, None)

    def clear_local_cache(self) -> None:
        self._items.clear()


class RedisSessionStore:
    """Redis SessionState store with sliding TTL so sessions survive server restarts."""

    def __init__(
        self,
        redis_client: Any,
        *,
        ttl_seconds: int = 3600,
        fallback: InMemorySessionStore | None = None,
    ) -> None:
        self._redis = redis_client
        self._ttl_seconds = ttl_seconds
        self._fallback = fallback

    @staticmethod
    def _key(session_id: str) -> str:
        return f"{_KEY_PREFIX}{session_id}"

    async def get(self, session_id: str) -> SessionState | None:
        key = self._key(session_id)
        try:
            raw = await self._redis.get(key)
            if raw is None:
                return None
            if isinstance(raw, bytes):
                raw = raw.decode("utf-8")
            await self._redis.expire(key, self._ttl_seconds)
            return SessionState.model_validate_json(str(raw))
        except Exception as exc:
            log.warning("redis_session_get_failed", session_id=session_id, error=type(exc).__name__)
            if self._fallback is not None:
                return await self._fallback.get(session_id)
            raise

    async def save(
        self, session_id: str, state: SessionState, *, ttl_seconds: int | None = None
    ) -> None:
        key = self._key(session_id)
        ttl = ttl_seconds if ttl_seconds is not None else self._ttl_seconds
        payload = state.model_dump_json()
        try:
            await self._redis.set(key, payload, ex=max(1, ttl))
        except Exception as exc:
            log.warning(
                "redis_session_save_failed",
                session_id=session_id,
                error=type(exc).__name__,
            )
            if self._fallback is not None:
                await self._fallback.save(session_id, state, ttl_seconds=ttl)
                return
            raise

    async def delete(self, session_id: str) -> None:
        key = self._key(session_id)
        try:
            await self._redis.delete(key)
        except Exception as exc:
            log.warning(
                "redis_session_delete_failed",
                session_id=session_id,
                error=type(exc).__name__,
            )
        if self._fallback is not None:
            await self._fallback.delete(session_id)


def apply_screen_diff(
    base_snapshot_dict: dict[str, Any] | None, diff: ScreenDiff
) -> ScreenSnapshot | None:
    """Reconstruct a full ScreenSnapshot from the prior snapshot plus a compact ScreenDiff."""
    if base_snapshot_dict is None:
        return None
    base = ScreenSnapshot.model_validate(base_snapshot_dict)
    if base.snapshot_id != diff.base_snapshot_id or base.package != diff.package:
        return None

    removed = set(diff.removed_ids)
    updated_by_id: dict[str, Element] = {el.id: el for el in diff.updated}
    merged: list[Element] = []
    seen_ids: set[str] = set()

    for el in base.elements:
        if el.id in removed:
            continue
        replacement = updated_by_id.get(el.id)
        chosen = replacement if replacement is not None else el
        merged.append(chosen)
        seen_ids.add(chosen.id)

    for el in diff.added:
        if el.id in removed:
            continue
        if el.id in seen_ids:
            merged = [el if cur.id == el.id else cur for cur in merged]
        else:
            merged.append(el)
            seen_ids.add(el.id)

    return ScreenSnapshot(
        snapshot_id=diff.snapshot_id,
        package=diff.package,
        window_class=base.window_class,
        activity_hint=base.activity_hint,
        screen_signature=diff.screen_signature or base.screen_signature,
        ui_locale_guess=base.ui_locale_guess,
        keyboard_visible=diff.keyboard_visible,
        sensitive=diff.sensitive,
        truncated=diff.truncated,
        elements=merged[:60],
    )


_override_store: SessionStateStore | None = None
_cached_store: SessionStateStore | None = None
_cached_key: tuple[str, int, str, bool] | None = None


def set_session_store(store: SessionStateStore | None) -> None:
    """Override the process-wide SessionStateStore (e.g. fake Redis in tests)."""
    global _override_store
    _override_store = store


def get_session_store() -> SessionStateStore:
    """Return the active SessionStateStore (Redis when enabled, TTL in-memory otherwise)."""
    global _cached_store, _cached_key
    if _override_store is not None:
        return _override_store

    settings = get_settings()
    key = (
        settings.redis_url,
        settings.session_state_ttl_seconds,
        settings.app_env,
        settings.redis_enabled,
    )
    if _cached_store is not None and _cached_key == key:
        return _cached_store

    fallback = InMemorySessionStore(ttl_seconds=settings.session_state_ttl_seconds)
    if settings.app_env == "test" or not settings.redis_enabled:
        _cached_store = fallback
    else:
        import redis.asyncio as aioredis

        client = aioredis.from_url(settings.redis_url, decode_responses=True)
        _cached_store = RedisSessionStore(
            client,
            ttl_seconds=settings.session_state_ttl_seconds,
            fallback=fallback,
        )
    _cached_key = key
    return _cached_store
