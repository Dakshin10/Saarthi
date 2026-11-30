"""CLI to promote N>=3 successful traces into candidate KB entries (Phase 10)."""
from __future__ import annotations

import argparse
import asyncio
import sys
from pathlib import Path

BACKEND_DIR = Path(__file__).resolve().parents[1] / "backend"
if str(BACKEND_DIR) not in sys.path:
    sys.path.insert(0, str(BACKEND_DIR))

from app.db.database import get_session_factory, init_db  # noqa: E402
from app.nav.promote import approve_candidate_destination, promote_ready_traces  # noqa: E402


async def _run(min_occurrences: int, approve_id: str | None) -> None:
    await init_db()
    factory = get_session_factory()
    async with factory() as db:
        promoted = await promote_ready_traces(db, min_occurrences=min_occurrences)
        print(f"Promoted {len(promoted)} candidate destinations: {promoted}")
        if approve_id:
            approved = await approve_candidate_destination(db, approve_id)
            print(f"Approved: {approved.id if approved else 'not found'}")
        await db.commit()


def main() -> int:
    parser = argparse.ArgumentParser(description="Promote verified Layer 2 traces to Layer 1 KB.")
    parser.add_argument("--min-occurrences", type=int, default=3)
    parser.add_argument("--approve", type=str, default=None)
    args = parser.parse_args()
    asyncio.run(_run(args.min_occurrences, args.approve))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
