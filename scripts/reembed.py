"""CLI to idempotently re-embed all nav_destinations in batches with rate-limit backoff."""
from __future__ import annotations

import argparse
import asyncio
import sys
from pathlib import Path
from typing import TYPE_CHECKING

if TYPE_CHECKING:
    from app.nav.reembed import ReembedSummary  # type: ignore[import-not-found]


def _ensure_backend_on_path() -> None:
    root = Path(__file__).resolve().parent.parent
    backend_dir = str(root / "backend")
    if backend_dir not in sys.path:
        sys.path.insert(0, backend_dir)


async def _run(args: argparse.Namespace) -> ReembedSummary:
    _ensure_backend_on_path()
    from app.db.database import get_session_factory, init_db  # type: ignore[import-not-found]
    from app.nav.reembed import reembed_destinations  # type: ignore[import-not-found]

    await init_db()
    async with get_session_factory()() as db:
        return await reembed_destinations(
            db,
            batch_size=args.batch_size,
            app_package=args.app,
            model_name=args.model,
            version=args.version,
            force=args.force,
            dry_run=args.dry_run,
            start_after_pk=args.start_after_pk,
            max_retries=args.max_retries,
            base_backoff_seconds=args.base_backoff,
        )


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="Re-embed nav_destinations with the configured Gemini embedding model."
    )
    parser.add_argument("--batch-size", type=int, default=16, help="Destinations per API batch.")
    parser.add_argument("--app", default=None, help="Filter by Android package name.")
    parser.add_argument("--model", default=None, help="Override target embedding model ID.")
    parser.add_argument("--version", default=None, help="Override target embedding version.")
    parser.add_argument(
        "--force",
        action="store_true",
        help="Re-embed even when model and version already match.",
    )
    parser.add_argument(
        "--dry-run",
        action="store_true",
        help="Count destinations needing re-embedding without writing.",
    )
    parser.add_argument(
        "--start-after-pk",
        type=int,
        default=0,
        help="Resume strictly after the given nav_destinations.pk.",
    )
    parser.add_argument("--max-retries", type=int, default=5, help="Retries on HTTP 429.")
    parser.add_argument(
        "--base-backoff",
        type=float,
        default=1.0,
        help="Initial exponential backoff delay (seconds) on HTTP 429.",
    )
    return parser


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    summary = asyncio.run(_run(args))
    print(
        f"reembed: scanned={summary.total_scanned} updated={summary.updated} "
        f"skipped={summary.skipped} failed={summary.failed} "
        f"batches={summary.batches} retries={summary.retries} "
        f"last_pk={summary.last_pk} rate_limited_stopped={summary.rate_limited_stopped}"
    )
    return 2 if summary.rate_limited_stopped else 0


if __name__ == "__main__":
    raise SystemExit(main())
