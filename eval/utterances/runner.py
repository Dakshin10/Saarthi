"""CLI runner for 150 synthetic EN / TA+mixed / HI+mixed utterances."""
from __future__ import annotations

import argparse
import json
import sys
from collections import defaultdict
from pathlib import Path
from typing import Any

REPO_ROOT = Path(__file__).resolve().parents[2]
BACKEND_DIR = REPO_ROOT / "backend"
if str(BACKEND_DIR) not in sys.path:
    sys.path.insert(0, str(BACKEND_DIR))

from app.agent.normalizer import get_transcript_normalizer  # noqa: E402

FIXTURES_PATH = Path(__file__).resolve().parent / "utterances_150.json"


def evaluate_utterances(items: list[dict[str, Any]]) -> dict[str, Any]:
    norm = get_transcript_normalizer()
    by_lang: dict[str, dict[str, int]] = defaultdict(lambda: {"total": 0, "ok": 0})
    failures: list[str] = []

    for item in items:
        lang = item["language"]
        by_lang[lang]["total"] += 1
        res = norm.normalize(item["utterance"], language=lang)
        gloss_low = res.english_gloss.lower()
        expected = [kw.lower() for kw in item["expected_keywords"]]
        if all(kw in gloss_low for kw in expected) and len(res.variants) >= 1:
            by_lang[lang]["ok"] += 1
        else:
            failures.append(f"{item['id']} ({lang}): '{item['utterance']}' -> '{res.english_gloss}'")

    total = sum(v["total"] for v in by_lang.values())
    ok = sum(v["ok"] for v in by_lang.values())
    return {
        "total": total,
        "ok": ok,
        "accuracy": (ok / total) if total else 0.0,
        "intent_accuracy": (ok / total) if total else 0.0,
        "by_language": dict(by_lang),
        "failures": failures,
    }


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--fixtures", type=Path, default=FIXTURES_PATH)
    parser.add_argument("--mode", choices=["offline", "live"], default="offline")
    args = parser.parse_args()
    data = json.loads(args.fixtures.read_text(encoding="utf-8"))
    report = evaluate_utterances(data["utterances"])
    print(f"Utterances Eval: {report['ok']}/{report['total']} ({report['accuracy']*100:.1f}%)")
    for lang, st in report["by_language"].items():
        print(f"  {lang:10s}: {st['ok']}/{st['total']}")
    return 0 if report["accuracy"] >= 0.95 else 1


if __name__ == "__main__":
    raise SystemExit(main())
