"""CLI to ingest Android debug crawl JSONL traces into the Navigation KB."""
from __future__ import annotations

import argparse
import asyncio
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "backend"))

from app.db.database import get_session_factory, init_db  # noqa: E402
from app.nav.ingest import ingest_jsonl_file  # noqa: E402


async def _run(trace_path: Path, strict_pii: bool) -> None:
    await init_db()
    async with get_session_factory()() as db:
        summary = await ingest_jsonl_file(db, trace_path, strict_pii=strict_pii)
    print(
        f"Ingested crawl trace: screens={summary.screens}, elements={summary.elements}, "
        f"edges={summary.edges}, verified_increments={summary.verified_increments}, "
        f"rejected_pii={summary.rejected_pii}"
    )


def main() -> None:
    parser = argparse.ArgumentParser(
        description="Ingest Saarthi crawl JSONL trace into Navigation KB."
    )
    parser.add_argument("trace", type=Path, help="Path to JSONL trace pulled from device/emulator")
    parser.add_argument(
        "--strict-pii",
        action="store_true",
        help="Fail immediately if any element/edge matches the server-side PII guard.",
    )
    args = parser.parse_args()
    asyncio.run(_run(args.trace, args.strict_pii))


if __name__ == "__main__":
    main()
