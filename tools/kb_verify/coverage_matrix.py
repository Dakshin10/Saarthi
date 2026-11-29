"""Generate Markdown KB coverage matrix across tasks x OEMs x locales."""
from __future__ import annotations

import json
from dataclasses import dataclass
from pathlib import Path
from typing import Any


@dataclass
class CoverageRow:
    seed_task_id: str
    oem: str
    system_lang: str
    status: str
    evidence: str
    teach_recordings_count: int
    replay_pass_count: int
    replay_fail_count: int


def build_coverage_from_seed(seed_path: Path) -> list[CoverageRow]:
    raw = json.loads(seed_path.read_text(encoding="utf-8"))
    rows: list[CoverageRow] = []
    for task in raw.get("tasks", []):
        task_id = str(task.get("id", "unknown"))
        variants: list[dict[str, Any]] = list(task.get("variants") or [])
        for variant in variants:
            oem_key = str(variant.get("oem", "any"))
            oem = "generic" if oem_key == "any" else oem_key
            rows.append(
                CoverageRow(
                    seed_task_id=task_id,
                    oem=oem,
                    system_lang="en",
                    status="seed",
                    evidence=str(variant.get("evidence", "model_prior")),
                    teach_recordings_count=0,
                    replay_pass_count=0,
                    replay_fail_count=0,
                )
            )
    return rows


def render_coverage_markdown(rows: list[CoverageRow]) -> str:
    total = len(rows)
    active = sum(1 for r in rows if r.status == "active")
    stale = sum(1 for r in rows if r.status == "stale")
    seed_only = sum(1 for r in rows if r.status == "seed")
    taught = sum(1 for r in rows if r.teach_recordings_count > 0)
    replayed = sum(1 for r in rows if r.replay_pass_count > 0)

    lines = [
        "# Saarthi Knowledge Base Coverage Matrix",
        "",
        f"- **Total Variants Tracked:** {total}",
        f"- **Active (Promoted):** {active}",
        f"- **Teach Recorded:** {taught}",
        f"- **Replay Passed:** {replayed}",
        f"- **Stale:** {stale}",
        f"- **Seed Only (Unverified):** {seed_only}",
        "",
        "| Task ID | OEM | Locale | Status | Evidence | Teach | Replay Pass | Replay Fail |",
        "| --- | --- | --- | --- | --- | ---: | ---: | ---: |",
    ]
    for r in sorted(rows, key=lambda x: (x.seed_task_id, x.oem, x.system_lang)):
        lines.append(
            f"| `{r.seed_task_id}` | `{r.oem}` | `{r.system_lang}` | `{r.status}` | "
            f"`{r.evidence}` | {r.teach_recordings_count} | "
            f"{r.replay_pass_count} | {r.replay_fail_count} |"
        )
    lines.append("")
    return "\n".join(lines)
