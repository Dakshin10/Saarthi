"""CLI wrapper to validate and import backend/app/recipes/seed/saarthi_kb_seed_v1.json."""
from __future__ import annotations

import argparse
import asyncio
import json
import os
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
BACKEND_DIR = ROOT / "backend"
if str(BACKEND_DIR) not in sys.path:
    sys.path.insert(0, str(BACKEND_DIR))

from app.db.database import get_session_factory, init_db  # noqa: E402
from app.nav.seed_importer import DEFAULT_SEED_PATH, import_kb_seed  # noqa: E402


async def _run(seed_path: Path, compute_embeddings: bool) -> dict[str, int]:
    await init_db()
    async with get_session_factory()() as db:
        summary = await import_kb_seed(
            db, seed_path=seed_path, compute_embeddings=compute_embeddings
        )
        await db.commit()
    return {
        "tasks_seen": summary.tasks_seen,
        "variants_imported": summary.variants_imported,
        "edges_created": summary.edges_created,
        "embeddings_computed": summary.embeddings_computed,
    }


def main() -> int:
    parser = argparse.ArgumentParser(description="Import Saarthi KB seed JSON into nav_* tables.")
    parser.add_argument("--seed", type=Path, default=DEFAULT_SEED_PATH)
    parser.add_argument("--no-embeddings", action="store_true")
    args = parser.parse_args()

    os.environ.setdefault("APP_ENV", "development")
    result = asyncio.run(_run(args.seed, not args.no_embeddings))
    print(json.dumps(result, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
