"""Automated headless App Memory coverage farm (strictly skips financial/remote packages)."""
from __future__ import annotations

import argparse
import asyncio
import json
import os
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parents[1]
BACKEND_DIR = ROOT / "backend"
if str(BACKEND_DIR) not in sys.path:
    sys.path.insert(0, str(BACKEND_DIR))

from app.db.database import get_session_factory, init_db  # noqa: E402
from app.nav.memory import (  # noqa: E402
    explore_page_now,
    is_package_memory_allowed,
    mine_composite_shortcuts,
)


class RefusedPackageError(ValueError):
    """Raised when coverage farm is pointed at a deny-listed or financial/remote app."""


def validate_farm_packages(packages: list[str]) -> tuple[list[str], list[str]]:
    """Separate allowed packages from refused financial/remote/deny-listed packages."""
    allowed: list[str] = []
    refused: list[str] = []
    for raw in packages:
        pkg = raw.strip()
        if not pkg or pkg.startswith("#"):
            continue
        if is_package_memory_allowed(pkg):
            allowed.append(pkg)
        else:
            refused.append(pkg)
    return allowed, refused


def parse_uiautomator_xml(xml_text: str) -> list[dict[str, Any]]:
    """Extract redacted UI element summaries from ADB uiautomator XML dump."""
    elements: list[dict[str, Any]] = []
    root = ET.fromstring(xml_text)
    for idx, node in enumerate(root.iter("node")):
        clickable = node.attrib.get("clickable") == "true"
        text = (node.attrib.get("text") or "").strip()
        desc = (node.attrib.get("content-desc") or "").strip()
        rid = (node.attrib.get("resource-id") or "").strip()
        cls = (node.attrib.get("class") or "android.view.View").strip()
        if not (clickable or text or desc):
            continue
        elements.append(
            {
                "id": f"e{idx}",
                "role": "button" if clickable else "text",
                "text": text[:60] if text else None,
                "desc": desc[:60] if desc else None,
                "resource_id": rid or None,
                "class_name": cls,
                "clickable": clickable,
            }
        )
    return elements


def _adb_cmd(*args: str, timeout: int = 12) -> str:
    res = subprocess.run(
        ["adb", *args],
        capture_output=True,
        text=True,
        timeout=timeout,
        check=False,
    )
    return res.stdout


def capture_live_screen_elements() -> list[dict[str, Any]]:
    _adb_cmd("shell", "uiautomator", "dump", "/sdcard/saarthi_dump.xml")
    xml_text = _adb_cmd("shell", "cat", "/sdcard/saarthi_dump.xml")
    if "<hierarchy" not in xml_text:
        return []
    return parse_uiautomator_xml(xml_text)


async def run_farm(
    packages: list[str],
    *,
    dry_run: bool = False,
    use_llm: bool = False,
    strict_reject: bool = False,
) -> dict[str, Any]:
    allowed, refused = validate_farm_packages(packages)
    if strict_reject and refused:
        raise RefusedPackageError(
            f"Refused sensitive/financial/remote packages: {', '.join(refused)}"
        )

    await init_db()
    explored_pages = 0
    composites = 0

    async with get_session_factory()() as db:
        for pkg in allowed:
            if dry_run:
                elems = [
                    {
                        "id": "e1",
                        "role": "button",
                        "text": "Settings",
                        "resource_id": f"{pkg}:id/settings",
                        "clickable": True,
                    },
                    {
                        "id": "e2",
                        "role": "button",
                        "text": "Search",
                        "resource_id": f"{pkg}:id/search",
                        "clickable": True,
                    },
                ]
            else:
                _adb_cmd("shell", "monkey", "-p", pkg, "-c", "android.intent.category.LAUNCHER", "1")
                await asyncio.sleep(1.5)
                elems = capture_live_screen_elements()

            if elems:
                pk = await explore_page_now(
                    db,
                    package=pkg,
                    elements=elems,
                    use_llm=use_llm,
                )
                if pk:
                    explored_pages += 1
                    composites += await mine_composite_shortcuts(db, package=pkg)
        await db.commit()

    return {
        "allowed_count": len(allowed),
        "refused_packages": refused,
        "explored_pages": explored_pages,
        "composites_mined": composites,
    }


def main() -> None:
    parser = argparse.ArgumentParser(description="Saarthi headless App Memory coverage farm")
    parser.add_argument(
        "--apps-file",
        default=str(ROOT / "scripts" / "seed_apps.txt"),
        help="File listing packages to index",
    )
    parser.add_argument("--package", action="append", default=[], help="Single package(s)")
    parser.add_argument("--dry-run", action="store_true", help="Run without physical ADB device")
    parser.add_argument("--use-llm", action="store_true", help="Use Groq FAST tier during explore")
    parser.add_argument(
        "--strict",
        action="store_true",
        help="Exit non-zero if any financial/remote package is passed",
    )
    args = parser.parse_args()

    os.environ.setdefault("APP_ENV", "development")
    pkgs = list(args.package)
    if not pkgs:
        pkgs = Path(args.apps_file).read_text(encoding="utf-8").splitlines()

    summary = asyncio.run(
        run_farm(
            pkgs,
            dry_run=args.dry_run,
            use_llm=args.use_llm,
            strict_reject=args.strict,
        )
    )
    print(json.dumps(summary, indent=2))


if __name__ == "__main__":
    main()
