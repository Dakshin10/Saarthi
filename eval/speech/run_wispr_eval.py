"""Speech evaluation runner for spike S1."""
from __future__ import annotations

import argparse
import csv
import json
import sys
from pathlib import Path

UTTERANCES_CSV = Path(__file__).parent / "utterances.csv"


def run_evaluation(summary: bool = False) -> dict:
    """
    Run Wispr evaluation on utterances.csv.
    Returns a dict with intent_accuracy, commit_to_final_p50_ms, commit_to_final_p95_ms.
    """
    if not UTTERANCES_CSV.exists():
        print("ERROR: eval/speech/utterances.csv not found. Run spike S1 first.", file=sys.stderr)
        return {}

    rows = []
    with UTTERANCES_CSV.open() as f:
        reader = csv.DictReader(f)
        rows = list(reader)

    if not rows:
        print("No utterances found in CSV.", file=sys.stderr)
        return {}

    correct = sum(1 for r in rows if r.get("correct_intent", "").lower() == "true")
    total = len(rows)
    accuracy = correct / total * 100 if total else 0

    latencies = [
        float(r["commit_to_final_ms"])
        for r in rows
        if r.get("commit_to_final_ms", "").replace(".", "", 1).isdigit()
    ]
    latencies.sort()
    p50 = latencies[int(len(latencies) * 0.5)] if latencies else -1
    p95 = latencies[int(len(latencies) * 0.95)] if latencies else -1

    result = {
        "total_utterances": total,
        "intent_accuracy_pct": round(accuracy, 1),
        "commit_to_final_p50_ms": round(p50, 1),
        "commit_to_final_p95_ms": round(p95, 1),
        "passes": accuracy >= 90,
    }

    if summary:
        print(json.dumps(result, indent=2))

    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--summary", action="store_true")
    args = parser.parse_args()
    run_evaluation(summary=args.summary)
