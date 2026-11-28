"""Import built-in JSON recipes into the Navigation Knowledge Base cleanly and idempotently."""
from __future__ import annotations

import argparse
import asyncio
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "backend"))

from app.db.database import get_session_factory, init_db  # noqa: E402
from app.nav.importer import import_all_recipes  # noqa: E402


async def _run(embed: bool) -> None:
    await init_db()
    async with get_session_factory()() as db:
        summary = await import_all_recipes(db, compute_embeddings=embed)
    print(
        f"Imported recipes: apps={summary.apps}, screens={summary.screens}, "
        f"elements={summary.elements}, edges={summary.edges}, destinations={summary.destinations}"
    )


def main() -> None:
    parser = argparse.ArgumentParser(description="Import Saarthi JSON recipes into Navigation KB.")
    parser.add_argument(
        "--embed",
        action="store_true",
        help="Compute Gemini embeddings for imported destinations (requires GEMINI_API_KEY).",
    )
    args = parser.parse_args()
    asyncio.run(_run(args.embed))


if __name__ == "__main__":
    main()
