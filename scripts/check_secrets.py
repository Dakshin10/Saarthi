"""Cross-platform G1 secret scanner for repo and optional APK."""
from __future__ import annotations

import re
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent

PATTERNS = [
    re.compile(r"fl-[A-Za-z0-9_-]{20,}"),
    re.compile(r"AIza[0-9A-Za-z_-]{35}"),
    re.compile(r"sk-[A-Za-z0-9]{20,}"),
    re.compile(r"GEMINI_API_KEY\s*=\s*[A-Za-z0-9_-]{10,}"),
    re.compile(r"WISPR_ORG_KEY\s*=\s*[A-Za-z0-9_-]{10,}"),
]

SKIP_DIRS = {".git", ".pytest_cache", ".mypy_cache", ".ruff_cache", "__pycache__", "build", ".dart_tool"}
SKIP_SUFFIXES = {".md", ".example", ".png", ".jpg", ".ico", ".pyc"}


SKIP_NAMES = {".env", "check_secrets.py", "check_secrets.sh"}


def scan_text(label: str, text: str) -> list[str]:
    hits: list[str] = []
    for pat in PATTERNS:
        if pat.search(text):
            hits.append(f"{label}: matched {pat.pattern}")
    return hits


def main() -> int:
    violations: list[str] = []
    for p in ROOT.rglob("*"):
        if not p.is_file():
            continue
        if any(part in SKIP_DIRS for part in p.parts):
            continue
        if p.suffix.lower() in SKIP_SUFFIXES or p.name in SKIP_NAMES:
            continue
        try:
            content = p.read_text(encoding="utf-8", errors="ignore")
        except OSError:
            continue
        violations.extend(scan_text(str(p.relative_to(ROOT)), content))

    if len(sys.argv) > 1:
        apk_path = Path(sys.argv[1])
        if apk_path.is_file():
            with zipfile.ZipFile(apk_path, "r") as zf:
                for name in zf.namelist():
                    data = zf.read(name).decode("utf-8", errors="ignore")
                    violations.extend(scan_text(f"{apk_path.name}:{name}", data))

    if violations:
        print("FAIL: secret patterns detected:")
        for v in violations:
            print(f"  - {v}")
        return 1

    print("OK: no secret patterns detected.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
