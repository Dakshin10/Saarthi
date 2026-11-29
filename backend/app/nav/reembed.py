"""Idempotent, resumable batch re-embedding pipeline for nav_destinations."""
from __future__ import annotations

import asyncio
from collections.abc import Awaitable, Callable, Sequence
from dataclasses import dataclass
from datetime import UTC, datetime

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.logging import get_logger
from app.db.models import NavAppRow, NavDestinationRow
from app.integrations.embedder import Embedder, GeminiRateLimitedError, get_embedder
from app.nav.search import _row_to_destination, destination_embedding_text

log = get_logger(__name__)

SleepFn = Callable[[float], Awaitable[None]]


@dataclass
class ReembedSummary:
    """Counters and checkpoint state returned by a re-embedding run."""

    total_scanned: int = 0
    updated: int = 0
    skipped: int = 0
    failed: int = 0
    batches: int = 0
    retries: int = 0
    rate_limited_stopped: bool = False
    last_pk: int = 0


def _needs_reembed(
    row: NavDestinationRow,
    *,
    target_model: str,
    target_version: str,
    target_dim: int,
    force: bool,
) -> bool:
    if force:
        return True
    if row.embedding is None:
        return True
    if row.embedding_model != target_model:
        return True
    if row.embedding_version != target_version:
        return True
    return len(row.embedding) != target_dim


async def _embed_with_backoff(
    embedder: Embedder,
    texts: Sequence[str],
    *,
    max_retries: int,
    base_backoff_seconds: float,
    sleep_fn: SleepFn,
    summary: ReembedSummary,
) -> list[list[float] | None] | None:
    attempt = 0
    while True:
        try:
            return await embedder.embed_batch(texts, task_type="RETRIEVAL_DOCUMENT")
        except GeminiRateLimitedError:
            if attempt >= max_retries:
                log.warning("reembed_rate_limit_exhausted", retries=attempt)
                summary.rate_limited_stopped = True
                return None
            delay = base_backoff_seconds * (2**attempt)
            attempt += 1
            summary.retries += 1
            log.warning("reembed_rate_limited_backoff", attempt=attempt, delay_seconds=delay)
            await sleep_fn(delay)


async def reembed_destinations(
    db: AsyncSession,
    *,
    embedder: Embedder | None = None,
    batch_size: int = 16,
    app_package: str | None = None,
    model_name: str | None = None,
    version: str | None = None,
    force: bool = False,
    dry_run: bool = False,
    start_after_pk: int = 0,
    max_retries: int = 5,
    base_backoff_seconds: float = 1.0,
    sleep_fn: SleepFn = asyncio.sleep,
) -> ReembedSummary:
    """Re-embed nav_destinations in committed batches; safe to interrupt and re-run."""
    active_embedder = embedder or get_embedder()
    target_model = model_name or active_embedder.model_name
    target_version = version or active_embedder.version
    target_dim = active_embedder.dimension
    batch_limit = max(1, batch_size)
    page_limit = max(batch_limit * 4, 64)

    summary = ReembedSummary(last_pk=start_after_pk)
    cursor_pk = start_after_pk
    pending: list[tuple[NavDestinationRow, str]] = []

    async def _flush_batch(items: list[tuple[NavDestinationRow, str]]) -> bool:
        if not items:
            return True
        if dry_run:
            summary.updated += len(items)
            summary.batches += 1
            summary.last_pk = items[-1][0].pk
            return True

        vecs = await _embed_with_backoff(
            active_embedder,
            [text for _, text in items],
            max_retries=max_retries,
            base_backoff_seconds=base_backoff_seconds,
            sleep_fn=sleep_fn,
            summary=summary,
        )
        if vecs is None:
            return False

        now = datetime.now(tz=UTC)
        batch_updated = 0
        batch_failed = 0
        for idx, (row, _) in enumerate(items):
            vec = vecs[idx] if idx < len(vecs) else None
            if vec is None:
                batch_failed += 1
                summary.failed += 1
                continue
            row.embedding = vec
            row.embedding_model = target_model
            row.embedding_version = target_version
            row.updated_at = now
            batch_updated += 1
            summary.updated += 1

        await db.commit()
        summary.batches += 1
        summary.last_pk = items[-1][0].pk
        log.info(
            "reembed_batch_committed",
            batch=summary.batches,
            updated=batch_updated,
            failed=batch_failed,
            last_pk=summary.last_pk,
        )
        return True

    while True:
        stmt = (
            select(NavDestinationRow, NavAppRow)
            .join(NavAppRow, NavDestinationRow.app_id == NavAppRow.id)
            .where(NavDestinationRow.pk > cursor_pk)
            .order_by(NavDestinationRow.pk.asc())
            .limit(page_limit)
        )
        if app_package:
            stmt = stmt.where(NavDestinationRow.package == app_package)

        rows = list((await db.execute(stmt)).all())
        if not rows:
            break

        for dr, app_row in rows:
            cursor_pk = dr.pk
            summary.total_scanned += 1
            if not _needs_reembed(
                dr,
                target_model=target_model,
                target_version=target_version,
                target_dim=target_dim,
                force=force,
            ):
                summary.skipped += 1
                continue

            dest = _row_to_destination(dr, app_row)
            text = destination_embedding_text(dest)
            if not text:
                summary.failed += 1
                continue
            pending.append((dr, text))

            if len(pending) >= batch_limit:
                ok = await _flush_batch(pending)
                pending = []
                if not ok:
                    return summary

    if pending:
        await _flush_batch(pending)

    return summary
