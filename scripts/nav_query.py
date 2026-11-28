"""CLI to query the Navigation Knowledge Base for a destination and step path."""
from __future__ import annotations

import argparse
import asyncio
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "backend"))

from app.db.database import get_session_factory, init_db  # noqa: E402
from app.nav.graph import find_path  # noqa: E402
from app.nav.search import search_destinations  # noqa: E402


async def _query(
    *,
    app: str | None,
    query: str,
    lang: str | None,
    from_sig: str | None,
    oem: str | None,
    top_k: int,
) -> int:
    await init_db()
    async with get_session_factory()() as db:
        matches = await search_destinations(
            db,
            query,
            app_package=app,
            language=lang,
            oem=oem,
            top_k=top_k,
        )
        if not matches:
            print(f"No matching destination found for q={query!r} app={app!r}")
            return 1

        top = matches[0]
        dest = top.destination
        print(
            f"Destination: {dest.id} | {dest.breadcrumb} "
            f"(score={top.score:.3f}, app={dest.app.package}, oem={dest.app.oem})"
        )
        if top.matched_descriptions:
            print(f"Descriptions: {', '.join(top.matched_descriptions[:3])}")

        path = await find_path(
            db,
            package=dest.app.package,
            destination_id=dest.id,
            from_signature=from_sig,
            version_range=dest.app.version_range,
            oem=dest.app.oem,
            system_lang=dest.app.system_lang,
        )
        if path is None:
            print(f"No path found to screen {dest.screen_signature}")
            return 2

        print(f"Steps ({len(path.steps)} total, cost={path.total_cost:.2f}):")
        for step in path.steps:
            suffix = " [terminal control]" if step.is_terminal_control else ""
            print(f"  {step.step_index}. [{step.action}] {step.caption}{suffix}")
        return 0


def main() -> None:
    parser = argparse.ArgumentParser(description="Query Saarthi Navigation Knowledge Base.")
    parser.add_argument("--app", default=None, help="Android package filter, e.g. com.whatsapp")
    parser.add_argument("--q", required=True, help="Natural language user query (en/ta/hi)")
    parser.add_argument(
        "--lang", default=None, help="Language filter: en | ta | hi (auto if omitted)"
    )
    parser.add_argument("--from-sig", default=None, help="Optional starting screen signature")
    parser.add_argument("--oem", default=None, help="Optional OEM filter (e.g. aosp, generic)")
    parser.add_argument("--top-k", type=int, default=5, help="Top-k destinations to consider")
    args = parser.parse_args()
    code = asyncio.run(
        _query(
            app=args.app,
            query=args.q,
            lang=args.lang,
            from_sig=args.from_sig,
            oem=args.oem,
            top_k=args.top_k,
        )
    )
    sys.exit(code)


if __name__ == "__main__":
    main()
