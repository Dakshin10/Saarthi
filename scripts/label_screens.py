"""CLI to label crawled Navigation KB screens using Gemini + review pending labels."""
from __future__ import annotations

import argparse
import asyncio
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "backend"))

from app.db.database import get_session_factory, init_db  # noqa: E402
from app.nav.labeller import label_crawled_screens, review_destinations_cli  # noqa: E402


async def _run(
    *,
    app: str | None,
    embed: bool,
    no_gemini: bool,
    review: bool,
) -> None:
    await init_db()
    async with get_session_factory()() as db:
        if not review:
            summary = await label_crawled_screens(
                db,
                app_package=app,
                compute_embeddings=embed,
                use_gemini=not no_gemini,
            )
            print(
                f"Labelled screens={summary.screens_labelled}, "
                f"destinations_saved={summary.destinations_saved}, "
                f"rate_limited={summary.rate_limited}"
            )
        else:
            await review_destinations_cli(db, app_package=app)


def main() -> None:
    parser = argparse.ArgumentParser(description="Label crawled screens and review destinations.")
    parser.add_argument("--app", default=None, help="Filter by package, e.g. com.android.settings")
    parser.add_argument(
        "--embed", action="store_true", help="Compute Gemini embeddings for labels."
    )
    parser.add_argument(
        "--no-gemini",
        action="store_true",
        help="Use deterministic offline label templates instead of calling Gemini.",
    )
    parser.add_argument(
        "--review",
        action="store_true",
        help="Interactively approve or edit pending (needs_review=True) destinations.",
    )
    args = parser.parse_args()
    asyncio.run(
        _run(
            app=args.app,
            embed=args.embed,
            no_gemini=args.no_gemini,
            review=args.review,
        )
    )


if __name__ == "__main__":
    main()
