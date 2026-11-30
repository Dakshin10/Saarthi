"""Phase 10: Opt-in redacted trace logging, KB promotion (N=3), and stale-edge detection."""
from __future__ import annotations

import hashlib
import json
import re
from collections import defaultdict
from datetime import UTC, datetime, timedelta
from typing import Any

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.db.models import (
    NavAppRow,
    NavDestinationRow,
    NavEdgeRow,
    NavScreenRow,
    NavTeachRecordingRow,
    NavVerifyRunRow,
    TraceLogRow,
)
from app.nav.ingest import detect_pii_reason
from app.nav.seed_schema import is_runtime_placeholder

_PII_PATTERNS = [
    re.compile(r"\b[6-9]\d{9}\b"),  # 10-digit Indian mobile
    re.compile(r"\b[\w.+-]+@[\w-]+\.[\w.-]+\b"),  # Email
    re.compile(r"\b[\w.-]+@(?:ok|ybl|ibl|axl|paytm|upi)[a-z0-9]*\b", re.IGNORECASE),  # UPI
    re.compile(r"\b\d{4}[\s-]?\d{4}[\s-]?\d{4}(?:[\s-]?\d{4})?\b"),  # Card/Aadhaar
]


def assert_trace_pii_free(goal: str, steps: list[dict[str, Any]]) -> None:
    """Reject any trace containing unredacted phone, email, UPI, or card/Aadhaar patterns."""
    blobs = [goal]
    for st in steps:
        for val in st.values():
            if isinstance(val, str):
                blobs.append(val)
    for text in blobs:
        for pat in _PII_PATTERNS:
            if pat.search(text):
                raise ValueError("Trace rejected by PII gate: unredacted sensitive token detected")


def compute_path_hash(steps: list[dict[str, Any]]) -> str:
    canonical = [
        {
            "from_sig": str(s.get("from_signature", "")),
            "to_sig": str(s.get("to_signature", "")),
            "selector_key": str(s.get("selector_key", "")),
            "action": str(s.get("action", "tap")),
        }
        for s in steps
    ]
    raw = json.dumps(canonical, sort_keys=True, separators=(",", ":"))
    return hashlib.sha256(raw.encode("utf-8")).hexdigest()[:32]


async def record_successful_trace(
    db: AsyncSession,
    *,
    install_id: str,
    consent_trace: bool,
    package: str,
    version_range: str = "*",
    oem: str = "generic",
    goal: str,
    steps: list[dict[str, Any]],
) -> TraceLogRow | None:
    """Persist a redacted successful Layer 2/3 trace ONLY when consent_trace=True."""
    if not consent_trace or not steps:
        return None
    assert_trace_pii_free(goal, steps)
    row = TraceLogRow(
        install_id=install_id,
        package=package,
        version_range=version_range or "*",
        oem=oem or "generic",
        goal=goal,
        path_hash=compute_path_hash(steps),
        steps_json=json.dumps(steps, ensure_ascii=False),
        status="success",
        promoted=False,
    )
    db.add(row)
    await db.flush()
    return row


async def _get_or_create_nav_app(
    db: AsyncSession,
    *,
    package: str,
    version_range: str,
    oem: str,
) -> NavAppRow:
    res = await db.execute(
        select(NavAppRow).where(
            NavAppRow.package == package,
            NavAppRow.version_range == version_range,
            NavAppRow.oem == oem,
            NavAppRow.system_lang == "en",
        )
    )
    row = res.scalar_one_or_none()
    if row is not None:
        return row
    row = NavAppRow(
        package=package,
        display_name=package.split(".")[-1].capitalize(),
        version_range=version_range,
        oem=oem,
        system_lang="en",
    )
    db.add(row)
    await db.flush()
    return row


async def promote_ready_traces(
    db: AsyncSession,
    *,
    min_occurrences: int = 3,
) -> list[str]:
    """Promote groups of >= min_occurrences identical traces into candidate KB entries."""
    res = await db.execute(
        select(TraceLogRow).where(
            TraceLogRow.status == "success",
            TraceLogRow.promoted.is_(False),
        )
    )
    rows = list(res.scalars().all())
    grouped: dict[tuple[str, str, str, str], list[TraceLogRow]] = defaultdict(list)
    for r in rows:
        grouped[(r.package, r.version_range, r.oem, r.path_hash)].append(r)

    promoted_dest_ids: list[str] = []
    for (pkg, ver, oem, path_hash), group in grouped.items():
        if len(group) < min_occurrences:
            continue
        rep = group[0]
        steps: list[dict[str, Any]] = json.loads(rep.steps_json)
        if not steps:
            continue
        app_row = await _get_or_create_nav_app(
            db, package=pkg, version_range=ver, oem=oem
        )

        # Ensure screens and candidate edges exist
        for st in steps:
            from_sig = str(st.get("from_signature", "unknown_from"))
            to_sig = str(st.get("to_signature", "unknown_to"))
            for sig in (from_sig, to_sig):
                existing_scr = await db.execute(
                    select(NavScreenRow).where(
                        NavScreenRow.app_id == app_row.id,
                        NavScreenRow.signature == sig,
                    )
                )
                if existing_scr.scalar_one_or_none() is None:
                    db.add(
                        NavScreenRow(
                            app_id=app_row.id,
                            package=pkg,
                            version_range=ver,
                            oem=oem,
                            system_lang="en",
                            signature=sig,
                            source="trace",
                        )
                    )
            sel_key = str(st.get("selector_key", "tap_target"))
            action = str(st.get("action", "tap"))
            existing_edge = await db.execute(
                select(NavEdgeRow).where(
                    NavEdgeRow.app_id == app_row.id,
                    NavEdgeRow.from_signature == from_sig,
                    NavEdgeRow.to_signature == to_sig,
                    NavEdgeRow.selector_key == sel_key,
                    NavEdgeRow.action == action,
                )
            )
            if existing_edge.scalar_one_or_none() is None:
                target_payload = {
                    "text": st.get("label") or sel_key,
                    "content_desc": st.get("label") or sel_key,
                    "view_id": st.get("view_id"),
                    "role": st.get("role", "button"),
                }
                db.add(
                    NavEdgeRow(
                        app_id=app_row.id,
                        package=pkg,
                        version_range=ver,
                        oem=oem,
                        system_lang="en",
                        from_signature=from_sig,
                        to_signature=to_sig,
                        target_json=json.dumps(target_payload),
                        selector_key=sel_key,
                        action=action,
                        source="trace",
                        verified_count=len(group),
                        status="candidate",
                        step_caption=str(st.get("instruction") or f"Tap {sel_key}"),
                    )
                )

        dest_id = f"trace_{pkg}_{path_hash[:12]}"
        final_sig = str(steps[-1].get("to_signature", "unknown_to"))
        existing_dest = await db.execute(
            select(NavDestinationRow).where(
                NavDestinationRow.app_id == app_row.id,
                NavDestinationRow.id == dest_id,
            )
        )
        if existing_dest.scalar_one_or_none() is None:
            db.add(
                NavDestinationRow(
                    id=dest_id,
                    app_id=app_row.id,
                    package=pkg,
                    version_range=ver,
                    oem=oem,
                    system_lang="en",
                    screen_signature=final_sig,
                    breadcrumb=rep.goal,
                    descriptions_json=json.dumps({"en": rep.goal}),
                    source="trace",
                    needs_review=True,
                )
            )
        for r in group:
            r.promoted = True
        promoted_dest_ids.append(dest_id)

    await db.flush()
    return promoted_dest_ids


def _requires_strict_promotion_gates(dest: NavDestinationRow) -> bool:
    return dest.source in ("web_seed", "human") or dest.evidence == "model_prior"


async def check_promotion_gates(
    db: AsyncSession,
    dest: NavDestinationRow,
    *,
    now: datetime | None = None,
) -> list[str]:
    """
    Verify strict promotion gates for web_seed / human / model_prior entries:
      1) >= 1 human Teach recording on this OEM
      2) >= 1 automated replay pass within the last 14 days on this OEM
      3) Every step edge has postconditions and passes PII/placeholder checks
    """
    if not _requires_strict_promotion_gates(dest):
        return []

    blockers: list[str] = []
    check_now = now or datetime.now(tz=UTC)

    # Gate 1: >= 1 Teach recording
    rec_count = dest.teach_recordings_count or 0
    teach_rows = (
        await db.execute(
            select(NavTeachRecordingRow).where(
                NavTeachRecordingRow.oem_family == dest.oem,
                (
                    (NavTeachRecordingRow.destination_id == dest.id)
                    | (NavTeachRecordingRow.seed_task_id == dest.seed_task_id)
                )
                if dest.seed_task_id
                else (NavTeachRecordingRow.destination_id == dest.id),
            )
        )
    ).scalars().all()
    if rec_count < 1 and not teach_rows:
        blockers.append(f"Gate 1: needs >= 1 Teach recording on OEM '{dest.oem}'")

    # Gate 2: >= 1 automated replay pass within last 14 days
    verify_rows = (
        await db.execute(
            select(NavVerifyRunRow).where(
                NavVerifyRunRow.destination_id == dest.id,
                NavVerifyRunRow.oem_family == dest.oem,
                NavVerifyRunRow.passed.is_(True),
            )
        )
    ).scalars().all()
    last_replay = dest.last_replay_at
    if last_replay is None and verify_rows:
        last_replay = max(r.ran_at for r in verify_rows if r.ran_at is not None)
    pass_count = max(dest.replay_pass_count or 0, len(verify_rows))
    if pass_count < 1 or last_replay is None:
        blockers.append(f"Gate 2: needs >= 1 passing replay run on OEM '{dest.oem}'")
    else:
        aware_replay = (
            last_replay if last_replay.tzinfo is not None else last_replay.replace(tzinfo=UTC)
        )
        if (check_now - aware_replay) > timedelta(days=14):
            blockers.append("Gate 2: latest passing replay is older than 14 days")

    # Gate 3: Edge postconditions + PII/placeholder gate
    edges = (
        await db.execute(
            select(NavEdgeRow).where(
                NavEdgeRow.app_id == dest.app_id,
                NavEdgeRow.status != "rejected",
            )
        )
    ).scalars().all()
    if not edges:
        blockers.append("Gate 3: no navigation edges recorded for destination")
    else:
        for edge in edges:
            if not edge.expected_after_json or not edge.to_signature:
                blockers.append("Gate 3: every step edge requires expected_after postcondition")
                break
            if (edge.step_caption and detect_pii_reason(edge.step_caption) is not None) or (
                edge.step_caption and is_runtime_placeholder(edge.step_caption)
            ):
                blockers.append("Gate 3: edge contains unredacted PII or placeholder text")
                break

    if detect_pii_reason(dest.breadcrumb) is not None:
        blockers.append("Gate 3: destination breadcrumb failed PII check")

    return blockers


async def approve_candidate_destination(
    db: AsyncSession,
    dest_id: str,
    *,
    enforce_strict_gates: bool = True,
) -> NavDestinationRow | None:
    """
    Approve candidate destination, preserve rich descriptions or label EN/TA/HI,
    compute embedding, and activate candidate/seed edges.
    """
    from app.agent.schemas import NavApp, NavDescriptions, NavDestination, NavSource
    from app.integrations.embedder import get_embedder
    from app.integrations.groq_client import embed_text
    from app.nav.labeller import _fallback_descriptions, lint_descriptions_dict
    from app.nav.search import destination_embedding_text

    res = await db.execute(
        select(NavDestinationRow).where(NavDestinationRow.id == dest_id)
    )
    dest = res.scalar_one_or_none()
    if dest is None:
        return None

    if enforce_strict_gates:
        blockers = await check_promotion_gates(db, dest)
        if blockers:
            raise ValueError("Promotion blocked: " + "; ".join(blockers))

    dest.needs_review = False
    dest.status = "active"

    # Preserve rich multilingual seed/edited descriptions when present;
    # fall back to labeller descriptions for trace entries.
    try:
        existing_descs = NavDescriptions.model_validate(json.loads(dest.descriptions_json or "{}"))
    except Exception:
        existing_descs = NavDescriptions()
    if existing_descs.en or existing_descs.ta or existing_descs.hi:
        descs = existing_descs
    else:
        descs = lint_descriptions_dict(_fallback_descriptions(dest.breadcrumb, dest.breadcrumb))
        dest.descriptions_json = json.dumps(descs.model_dump(), ensure_ascii=False)
    try:
        dest_model = NavDestination(
            id=dest.id,
            app=NavApp(
                package=dest.package,
                display_name=dest.package.split(".")[-1].capitalize(),
                version_range=dest.version_range,
                oem=dest.oem,
                system_lang=dest.system_lang,
            ),
            screen_signature=dest.screen_signature,
            breadcrumb=dest.breadcrumb,
            descriptions=descs,
            sensitive=dest.sensitive,
            source=NavSource(dest.source),
            needs_review=False,
            status="active",
            evidence=dest.evidence,
        )
        emb = await embed_text(
            destination_embedding_text(dest_model),
            task_type="RETRIEVAL_DOCUMENT",
        )
        if emb is not None:
            dest.embedding = emb
            embedder = get_embedder()
            dest.embedding_model = embedder.model_name
            dest.embedding_version = getattr(embedder, "model_version", "2")
    except Exception:
        pass

    edge_res = await db.execute(
        select(NavEdgeRow).where(
            NavEdgeRow.app_id == dest.app_id,
            NavEdgeRow.status.in_(["candidate", "seed"]),
        )
    )
    for edge in edge_res.scalars().all():
        edge.status = "active"
    await db.flush()
    return dest


async def record_edge_outcome(
    db: AsyncSession,
    edge_id: int,
    *,
    success: bool,
    stale_fail_threshold: int = 3,
) -> NavEdgeRow | None:
    """Update verified_count or fail_count on a KB edge; mark stale after K failures."""
    res = await db.execute(select(NavEdgeRow).where(NavEdgeRow.id == edge_id))
    edge = res.scalar_one_or_none()
    if edge is None:
        return None
    if success:
        edge.verified_count += 1
        edge.last_verified = datetime.now(UTC)
    else:
        edge.fail_count += 1
        if edge.fail_count >= stale_fail_threshold:
            edge.status = "stale"
    await db.flush()
    return edge
