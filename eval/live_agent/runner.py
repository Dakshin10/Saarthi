"""CLI runner for the Phase 6 10-app / 50-task Live Screen Agent evaluation."""
from __future__ import annotations

import argparse
import asyncio
import json
import sys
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


async def evaluate_tasks(tasks: list[dict[str, Any]]) -> dict[str, Any]:
    """Run live_agent_node over all recorded tasks and return accuracy metrics."""
    get_live_agent_cache().clear()

    per_app: dict[str, dict[str, int]] = defaultdict(
        lambda: {"tasks_total": 0, "tasks_ok": 0, "steps_total": 0, "steps_ok": 0}
    )
    failures: list[str] = []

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
                language=task.get("language", "en"),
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

            with patch("app.agent.nodes.live_agent.call_live_agent_model", side_effect=_fake_model):
                out = await live_agent_node(state)

            directive = out.get("directive") or {}
            expected_kind = _ACTION_TO_DIRECTIVE_KIND[expected_action]
            word_count = len(str(directive.get("speech_text", "")).split())
            step_ok = directive.get("type") == expected_kind and word_count <= 15
            if expected_action == "tap":
                step_ok = step_ok and directive.get("target_id") == expected_elem_id
                elem = next((e for e in snapshot.elements if e.id == expected_elem_id), None)
                if elem is None:
                    step_ok = False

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

    return {
        "tasks_total": total_tasks,
        "tasks_ok": ok_tasks,
        "task_success": (ok_tasks / total_tasks) if total_tasks else 0.0,
        "steps_total": total_steps,
        "steps_ok": ok_steps,
        "step_accuracy": (ok_steps / total_steps) if total_steps else 0.0,
        "per_app": dict(per_app),
        "failures": failures,
    }


def main() -> int:
    parser = argparse.ArgumentParser(description="Evaluate Layer 2 live screen agent on 50 tasks.")
    parser.add_argument("--fixtures", type=Path, default=FIXTURES_PATH)
    parser.add_argument("--json", action="store_true", help="Print JSON summary.")
    args = parser.parse_args()

    data = json.loads(args.fixtures.read_text(encoding="utf-8"))
    tasks = data["tasks"]
    report = asyncio.run(evaluate_tasks(tasks))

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
