"""KB Freshness Engine: version staleness detection, consented telemetry decay & digest."""
from __future__ import annotations

import json
from dataclasses import dataclass
from pathlib import Path

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.db.models import NavDestinationRow


@dataclass
class OutcomeUpdateResult:
    recorded: bool
    decayed: bool
    success_rate: float | None
    sample_count: int


async def check_version_staleness(
    db: AsyncSession,
    *,
    package: str,
    oem: str | None = None,
    observed_app_version_code: int | None = None,
    observed_os_build: str | None = None,
) -> list[str]:
    """
    Mark active destinations for `(package, oem)` as `stale` whenever an unseen
    `app_version_code` or `os_build` is observed in the field.
    Stale destinations remain searchable/usable while their selectors still resolve.
    """
    if not observed_app_version_code and not observed_os_build:
        return []

    stmt = select(NavDestinationRow).where(
        NavDestinationRow.package == package,
        NavDestinationRow.status == "active",
    )
    if oem:
        stmt = stmt.where(NavDestinationRow.oem == oem.strip().lower())

    rows = (await db.execute(stmt)).scalars().all()
    marked: list[str] = []
    for dest in rows:
        ver_changed = bool(
            observed_app_version_code
            and dest.verified_app_version_code is not None
            and dest.verified_app_version_code != observed_app_version_code
        )
        os_changed = bool(
            observed_os_build
            and dest.verified_os_build
            and dest.verified_os_build.strip() != observed_os_build.strip()
        )
        if ver_changed or os_changed:
            dest.status = "stale"
            marked.append(dest.id)

    if marked:
        await db.flush()
    return marked


async def record_consented_field_outcome(
    db: AsyncSession,
    *,
    destination_id: str,
    success: bool,
    consent_trace: bool,
    window_size: int = 20,
    min_samples: int = 5,
    decay_threshold: float = 0.70,
) -> OutcomeUpdateResult:
    """
    Record a binary field navigation outcome strictly when `consent_trace=True`.
    When rolling last-`window_size` success rate falls below `decay_threshold`,
    flags the destination as `needs_review=True` and `status='stale'` for re-verification.
    """
    if not consent_trace:
        return OutcomeUpdateResult(
            recorded=False,
            decayed=False,
            success_rate=None,
            sample_count=0,
        )

    dest = (
        await db.execute(
            select(NavDestinationRow).where(NavDestinationRow.id == destination_id)
        )
    ).scalars().first()
    if dest is None:
        return OutcomeUpdateResult(
            recorded=False,
            decayed=False,
            success_rate=None,
            sample_count=0,
        )

    try:
        raw_window = json.loads(dest.recent_outcomes_json or "[]")
        window = [1 if int(x) else 0 for x in raw_window if x in (0, 1, True, False)]
    except Exception:
        window = []

    window.append(1 if success else 0)
    if len(window) > window_size:
        window = window[-window_size:]

    dest.recent_outcomes_json = json.dumps(window)
    rate = sum(window) / len(window)
    decayed = False
    if len(window) >= min_samples and rate < decay_threshold:
        dest.needs_review = True
        if dest.status == "active":
            dest.status = "stale"
        decayed = True

    await db.flush()
    return OutcomeUpdateResult(
        recorded=True,
        decayed=decayed,
        success_rate=round(rate, 4),
        sample_count=len(window),
    )


async def generate_weekly_freshness_digest(
    db: AsyncSession,
    output_path: Path | None = None,
) -> str:
    """Generate Markdown KB freshness digest across active/stale/seed/rejected states."""
    rows = (await db.execute(select(NavDestinationRow))).scalars().all()
    total = len(rows)
    active = sum(1 for r in rows if r.status == "active")
    stale = sum(1 for r in rows if r.status == "stale")
    seed = sum(1 for r in rows if r.status == "seed")
    rejected = sum(1 for r in rows if r.status == "rejected")
    needs_review = sum(1 for r in rows if r.needs_review)

    by_oem: dict[str, dict[str, int]] = {}
    for r in rows:
        bucket = by_oem.setdefault(
            r.oem, {"active": 0, "stale": 0, "seed": 0, "rejected": 0}
        )
        bucket[r.status] = bucket.get(r.status, 0) + 1

    lines = [
        "## Weekly KB Freshness Digest",
        "",
        f"- **Total Destinations:** {total}",
        f"- **Active:** {active}",
        f"- **Stale (Needs Re-verification):** {stale}",
        f"- **Seed Only:** {seed}",
        f"- **Rejected:** {rejected}",
        f"- **Pending Review:** {needs_review}",
        "",
        "| OEM | Active | Stale | Seed | Rejected |",
        "| --- | ---: | ---: | ---: | ---: |",
    ]
    for oem_key in sorted(by_oem):
        counts = by_oem[oem_key]
        lines.append(
            f"| `{oem_key}` | {counts['active']} | {counts['stale']} | "
            f"{counts['seed']} | {counts['rejected']} |"
        )
    lines.append("")
    digest = "\n".join(lines)

    if output_path is not None:
        output_path.parent.mkdir(parents=True, exist_ok=True)
        existing = output_path.read_text(encoding="utf-8") if output_path.exists() else ""
        marker = "## Weekly KB Freshness Digest"
        if marker in existing:
            prefix = existing.split(marker, 1)[0].rstrip()
            output_path.write_text(f"{prefix}\n\n{digest}", encoding="utf-8")
        elif existing:
            output_path.write_text(f"{existing.rstrip()}\n\n{digest}", encoding="utf-8")
        else:
            output_path.write_text(digest, encoding="utf-8")

    return digest
