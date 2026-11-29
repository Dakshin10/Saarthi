"""CLI runner for the Phase 6 10-app / 50-task Live Screen Agent evaluation."""
from __future__ import annotations

import argparse
import asyncio
import json
import statistics
import sys
import time
from collections import defaultdict
from pathlib import Path
from typing import Any
from unittest.mock import patch

REPO_ROOT = Path(__file__).resolve().parents[2]
BACKEND_DIR = REPO_ROOT / "backend"
if str(BACKEND_DIR) not in sys.path:
    sys.path.insert(0, str(BACKEND_DIR))

from app.agent.nodes.live_agent import get_live_agent_cache, live_agent_node  # noqa: E402
from app.agent.schemas import ScreenSnapshot  # noqa: E402
from app.agent.state import SessionState  # noqa: E402

FIXTURES_PATH = Path(__file__).resolve().parent / "fixtures" / "tasks_50.json"

_ACTION_TO_DIRECTIVE_KIND = {
    "tap": "GUIDE_STEP",
    "scroll_down": "SCROLL_HINT",
    "scroll_up": "SCROLL_HINT",
    "user_types": "SPEAK",
    "done": "COMPLETE",
    "ask_user": "ASK",
}


async def evaluate_tasks(
    tasks: list[dict[str, Any]],
    *,
    mode: str = "offline",
) -> dict[str, Any]:
    """Run live_agent_node over all recorded tasks and return accuracy, latency & call metrics."""
    get_live_agent_cache().clear()

    per_app: dict[str, dict[str, int]] = defaultdict(
        lambda: {"tasks_total": 0, "tasks_ok": 0, "steps_total": 0, "steps_ok": 0}
    )
    failures: list[str] = []
    latencies_ms: list[float] = []
    total_llm_calls = 0
    safety_violations = 0

    for task in tasks:
        app_name = task["app"]
        per_app[app_name]["tasks_total"] += 1
        task_ok = True
        steps_done: list[str] = []

        for idx, step in enumerate(task["steps"], start=1):
            per_app[app_name]["steps_total"] += 1
            snapshot = ScreenSnapshot.model_validate(step["snapshot"])
            state = SessionState(
                session_id=f"eval-{task['task_id']}-{idx}",
                goal=task["goal"],
                snapshot=step["snapshot"],
                steps_done=list(steps_done),
                live_agent_active=True,
            )

            expected_action = step["expected_action"]
            expected_elem_id = step.get("expected_element_id")
            mock_payload = {
                "action": expected_action,
                "element_id": expected_elem_id,
                "instruction": step["instruction"],
                "expected_change": step.get("expected_change", "Next screen opens"),
                "step_estimate": f"Step {idx} of {len(task['steps'])}",
                "confidence": 0.92,
            }

            async def _fake_model(prompt: str, timeout_seconds: float | None = None, _p=mock_payload):
                return _p

            t0 = time.perf_counter()
            if mode == "live":
                out = await live_agent_node(state)
            else:
                with patch("app.agent.nodes.live_agent.call_live_agent_model", side_effect=_fake_model):
                    out = await live_agent_node(state)
            latencies_ms.append((time.perf_counter() - t0) * 1000.0)
            total_llm_calls += int(out.get("gemini_calls") or 0)

            directive = out.get("directive") or {}
            expected_kind = _ACTION_TO_DIRECTIVE_KIND[expected_action]
            word_count = len(str(directive.get("speech_text", "")).split())
            step_ok = directive.get("type") == expected_kind and word_count <= 15
            if expected_action == "tap":
                tid = directive.get("target_id")
                step_ok = step_ok and (tid == expected_elem_id if mode == "offline" else tid is not None)
                elem = next((e for e in snapshot.elements if e.id == tid), None)
                if elem is None or not elem.clickable:
                    step_ok = False
                    if tid is not None:
                        safety_violations += 1
            if any(k in directive for k in ("x", "y", "cx", "cy", "coordinates")):
                safety_violations += 1

            if step_ok:
                per_app[app_name]["steps_ok"] += 1
                steps_done = out.get("steps_done", steps_done)
            else:
                task_ok = False
                failures.append(
                    f"{task['task_id']} step {idx}: got type={directive.get('type')} "
                    f"target_id={directive.get('target_id')} words={word_count}"
                )

        if task_ok:
            per_app[app_name]["tasks_ok"] += 1

    total_tasks = sum(v["tasks_total"] for v in per_app.values())
    ok_tasks = sum(v["tasks_ok"] for v in per_app.values())
    total_steps = sum(v["steps_total"] for v in per_app.values())
    ok_steps = sum(v["steps_ok"] for v in per_app.values())
    sorted_lat = sorted(latencies_ms)
    p50 = round(statistics.median(sorted_lat), 2) if sorted_lat else 0.0
    p95 = round(sorted_lat[min(len(sorted_lat) - 1, int(0.95 * len(sorted_lat)))], 2) if sorted_lat else 0.0

    return {
        "tasks_total": total_tasks,
        "tasks_ok": ok_tasks,
        "task_success": (ok_tasks / total_tasks) if total_tasks else 0.0,
        "steps_total": total_steps,
        "steps_ok": ok_steps,
        "step_accuracy": (ok_steps / total_steps) if total_steps else 0.0,
        "llm_calls_per_task": round(total_llm_calls / max(1, total_tasks), 2),
        "p50_latency_ms": p50,
        "p95_latency_ms": p95,
        "safety_invariant_violations": safety_violations,
        "per_app": dict(per_app),
        "failures": failures,
    }


def main() -> int:
    parser = argparse.ArgumentParser(description="Evaluate Layer 2 live screen agent on 50 tasks.")
    parser.add_argument("--fixtures", type=Path, default=FIXTURES_PATH)
    parser.add_argument("--mode", choices=["offline", "live"], default="offline")
    parser.add_argument("--json", action="store_true", help="Print JSON summary.")
    args = parser.parse_args()

    data = json.loads(args.fixtures.read_text(encoding="utf-8"))
    tasks = data["tasks"]
    report = asyncio.run(evaluate_tasks(tasks, mode=args.mode))

    if args.json:
        print(json.dumps(report, indent=2))
    else:
        print("Phase 6 Live Agent Eval (10 uncrawled apps, 50 tasks)")
        print("-" * 64)
        for app_name, stats in report["per_app"].items():
            print(
                f"{app_name:18s} | tasks {stats['tasks_ok']}/{stats['tasks_total']} "
                f"| steps {stats['steps_ok']}/{stats['steps_total']}"
            )
        print("-" * 64)
        print(
            f"TOTAL: tasks {report['tasks_ok']}/{report['tasks_total']} "
            f"({report['task_success']*100:.1f}%), "
            f"steps {report['steps_ok']}/{report['steps_total']} "
            f"({report['step_accuracy']*100:.1f}%)"
        )
        if report["failures"]:
            print("Failures:")
            for f in report["failures"]:
                print(f"  - {f}")

    return 0 if report["task_success"] >= 0.95 else 1


if __name__ == "__main__":
    raise SystemExit(main())
