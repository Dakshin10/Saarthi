"""Intent fidelity evaluation gate & unit regressions (Part B3)."""
from __future__ import annotations

import json
import sys
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[3]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from eval.intent_fidelity_runner import FIXTURES_PATH, evaluate_intent_fidelity  # noqa: E402


def test_intent_fidelity_corpus_coverage() -> None:
    lines = [
        json.loads(line)
        for line in FIXTURES_PATH.read_text(encoding="utf-8").splitlines()
        if line.strip()
    ]
    assert len(lines) >= 120
    by_lang: dict[str, int] = {}
    for row in lines:
        by_lang[row["lang"]] = by_lang.get(row["lang"], 0) + 1
    assert by_lang.get("en", 0) >= 40
    assert by_lang.get("ta", 0) >= 40
    assert by_lang.get("hi", 0) >= 40


@pytest.mark.asyncio
async def test_intent_fidelity_eval_gate() -> None:
    metrics = await evaluate_intent_fidelity()
    assert metrics["class_pct"] == 100.0, f"Class mismatches: {metrics['failures']}"
    assert metrics["direction_pct"] == 100.0, f"Direction mismatches: {metrics['failures']}"
    assert metrics["package_pct"] == 100.0, f"Package/recipe mismatches: {metrics['failures']}"
    assert (
        metrics["overall_pct"] >= 95.0
    ), f"Overall {metrics['overall_pct']}% < 95%: {metrics['failures']}"
