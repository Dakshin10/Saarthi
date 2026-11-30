"""Admin endpoints for reviewing and approving trace-promoted KB candidates (Phase 10)."""
from __future__ import annotations

import html
import json
from datetime import UTC, datetime
from typing import Annotated, Any

from fastapi import APIRouter, Depends, Header, HTTPException, Response, status
from fastapi.responses import HTMLResponse
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.agent.schemas import NavDescriptions, NavGraphSubset
from app.core.auth import get_current_install_id, require_admin_jwt
from app.core.config import get_settings
from app.db.database import get_db
from app.db.models import NavAppRow, NavDestinationRow, NavEdgeRow, NavVerifyRunRow
from app.nav.graph import build_nav_graph_subset
from app.nav.ingest import detect_pii_reason
from app.nav.packs import build_app_memory_pack, list_pack_manifests
from app.nav.promote import approve_candidate_destination, check_promotion_gates
from app.nav.teach_merge import TeachRecordingIn, merge_teach_recording

router = APIRouter(prefix="/nav", tags=["nav-admin"])


class CandidateDestinationOut(BaseModel):
    id: str
    package: str
    version_range: str
    oem: str
    screen_signature: str
    breadcrumb: str
    needs_review: bool
    source: str = "recipe"
    status: str = "active"
    evidence: str = "recipe"
    system_lang: str = "en"
    seed_task_id: str | None = None
    teach_recordings_count: int = 0
    replay_pass_count: int = 0
    replay_fail_count: int = 0
    last_replay_at: str | None = None
    promotion_blockers: list[str] = Field(default_factory=list)


class CandidatePatchIn(BaseModel):
    breadcrumb: str | None = None
    descriptions: NavDescriptions | None = None
    done_when_labels: list[str] | None = None


class CandidateSplitIn(BaseModel):
    oem: str | None = None
    version_range: str | None = None
    system_lang: str | None = None


async def _to_candidate_out(
    db: AsyncSession, r: NavDestinationRow
) -> CandidateDestinationOut:
    blockers = await check_promotion_gates(db, r)
    return CandidateDestinationOut(
        id=r.id,
        package=r.package,
        version_range=r.version_range,
        oem=r.oem,
        screen_signature=r.screen_signature,
        breadcrumb=r.breadcrumb,
        needs_review=r.needs_review,
        source=r.source,
        status=r.status,
        evidence=r.evidence,
        system_lang=r.system_lang,
        seed_task_id=r.seed_task_id,
        teach_recordings_count=r.teach_recordings_count or 0,
        replay_pass_count=r.replay_pass_count or 0,
        replay_fail_count=r.replay_fail_count or 0,
        last_replay_at=r.last_replay_at.isoformat() if r.last_replay_at else None,
        promotion_blockers=blockers,
    )


@router.get("/candidates", response_model=list[CandidateDestinationOut])
async def list_candidate_destinations(
    oem: str | None = None,
    package: str | None = None,
    source: str | None = None,
    status_filter: str | None = None,
    db: AsyncSession = Depends(get_db),  # noqa: B008
) -> list[CandidateDestinationOut]:
    stmt = select(NavDestinationRow).where(NavDestinationRow.needs_review.is_(True))
    if oem:
        stmt = stmt.where(NavDestinationRow.oem == oem.strip().lower())
    if package:
        stmt = stmt.where(NavDestinationRow.package == package.strip())
    if source:
        stmt = stmt.where(NavDestinationRow.source == source.strip())
    if status_filter:
        stmt = stmt.where(NavDestinationRow.status == status_filter.strip())
    res = await db.execute(stmt)
    return [await _to_candidate_out(db, r) for r in res.scalars().all()]


@router.post("/candidates/{dest_id}/approve", response_model=CandidateDestinationOut)
async def approve_candidate(
    dest_id: str,
    _admin_id: Annotated[str, Depends(require_admin_jwt)],
    db: AsyncSession = Depends(get_db),  # noqa: B008
) -> CandidateDestinationOut:
    try:
        dest = await approve_candidate_destination(db, dest_id, enforce_strict_gates=True)
    except ValueError as exc:
        raise HTTPException(
            status_code=status.HTTP_409_CONFLICT,
            detail=str(exc),
        ) from exc
    if dest is None:
        raise HTTPException(
            status_code=status.HTTP_404_NOT_FOUND,
            detail="Candidate destination not found",
        )
    await db.commit()
    return await _to_candidate_out(db, dest)


@router.patch("/candidates/{dest_id}", response_model=CandidateDestinationOut)
async def patch_candidate(
    dest_id: str,
    body: CandidatePatchIn,
    _admin_id: Annotated[str, Depends(require_admin_jwt)],
    db: AsyncSession = Depends(get_db),  # noqa: B008
) -> CandidateDestinationOut:
    dest = (
        await db.execute(select(NavDestinationRow).where(NavDestinationRow.id == dest_id))
    ).scalars().first()
    if dest is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Not found")
    if body.breadcrumb is not None:
        if detect_pii_reason(body.breadcrumb) is not None:
            raise HTTPException(
                status_code=status.HTTP_422_UNPROCESSABLE_CONTENT,
                detail="PII in breadcrumb",
            )
        dest.breadcrumb = body.breadcrumb.strip()
    if body.descriptions is not None:
        for txt in (
            *body.descriptions.en,
            *body.descriptions.ta,
            *body.descriptions.hi,
            *body.descriptions.ta_roman,
            *body.descriptions.hi_roman,
        ):
            if detect_pii_reason(txt) is not None:
                raise HTTPException(
                    status_code=status.HTTP_422_UNPROCESSABLE_CONTENT,
                    detail="PII in descriptions",
                )
        dest.descriptions_json = body.descriptions.model_dump_json()
    if body.done_when_labels is not None:
        for lbl in body.done_when_labels:
            if detect_pii_reason(lbl) is not None:
                raise HTTPException(
                    status_code=status.HTTP_422_UNPROCESSABLE_CONTENT,
                    detail="PII in done_when_labels",
                )
        dest.done_when_json = json.dumps(body.done_when_labels, ensure_ascii=False)
    await db.commit()
    return await _to_candidate_out(db, dest)


@router.post(
    "/candidates/{dest_id}/split",
    response_model=CandidateDestinationOut,
    status_code=status.HTTP_201_CREATED,
)
async def split_candidate(
    dest_id: str,
    body: CandidateSplitIn,
    _admin_id: Annotated[str, Depends(require_admin_jwt)],
    db: AsyncSession = Depends(get_db),  # noqa: B008
) -> CandidateDestinationOut:
    src = (
        await db.execute(select(NavDestinationRow).where(NavDestinationRow.id == dest_id))
    ).scalars().first()
    if src is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Not found")

    new_oem = (body.oem or src.oem).strip().lower()
    new_ver = (body.version_range or src.version_range).strip()
    new_lang = (body.system_lang or src.system_lang).strip().lower()
    new_id = f"{src.id}.{new_oem}.{new_lang}"
    if new_ver != "*":
        new_id = f"{new_id}.{new_ver}"

    app_row = (
        await db.execute(
            select(NavAppRow).where(
                NavAppRow.package == src.package,
                NavAppRow.version_range == new_ver,
                NavAppRow.oem == new_oem,
                NavAppRow.system_lang == new_lang,
            )
        )
    ).scalar_one_or_none()
    if app_row is None:
        app_row = NavAppRow(
            package=src.package,
            display_name=src.package.rsplit(".", 1)[-1].title(),
            version_range=new_ver,
            oem=new_oem,
            system_lang=new_lang,
        )
        db.add(app_row)
        await db.flush()

    cloned = NavDestinationRow(
        id=new_id,
        app_id=app_row.id,
        package=src.package,
        version_range=new_ver,
        oem=new_oem,
        system_lang=new_lang,
        screen_signature=src.screen_signature,
        fuzzy_fingerprint=src.fuzzy_fingerprint,
        target_control_json=src.target_control_json,
        breadcrumb=src.breadcrumb,
        descriptions_json=src.descriptions_json,
        sensitive=src.sensitive,
        source="human",
        needs_review=True,
        status="seed",
        evidence=src.evidence,
        seed_task_id=src.seed_task_id,
        sources_json=src.sources_json,
        done_when_json=src.done_when_json,
    )
    db.add(cloned)
    await db.commit()
    return await _to_candidate_out(db, cloned)


@router.post("/candidates/{dest_id}/reject", response_model=CandidateDestinationOut)
async def reject_candidate(
    dest_id: str,
    _admin_id: Annotated[str, Depends(require_admin_jwt)],
    db: AsyncSession = Depends(get_db),  # noqa: B008
) -> CandidateDestinationOut:
    dest = (
        await db.execute(select(NavDestinationRow).where(NavDestinationRow.id == dest_id))
    ).scalars().first()
    if dest is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Not found")
    dest.status = "rejected"
    dest.needs_review = False
    await db.commit()
    return await _to_candidate_out(db, dest)


@router.get("/admin-ui", response_class=HTMLResponse)
async def nav_admin_review_ui(
    _admin_id: Annotated[str, Depends(require_admin_jwt)],
    db: AsyncSession = Depends(get_db),  # noqa: B008
) -> HTMLResponse:
    if get_settings().app_env == "production":
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Not found")
    res = await db.execute(
        select(NavDestinationRow).where(NavDestinationRow.needs_review.is_(True))
    )
    rows = res.scalars().all()
    items_html = []
    for r in rows:
        blockers = await check_promotion_gates(db, r)
        blk_text = ", ".join(blockers) if blockers else "READY"
        items_html.append(
            "<tr>"
            f"<td>{html.escape(r.id)}</td>"
            f"<td>{html.escape(r.oem)} / {html.escape(r.system_lang)}</td>"
            f"<td>{html.escape(r.evidence)} ({html.escape(r.source)})</td>"
            f"<td>teach={r.teach_recordings_count} pass={r.replay_pass_count}</td>"
            f"<td>{html.escape(blk_text)}</td>"
            "</tr>"
        )
    body = (
        "<!doctype html><html><body><h1>Saarthi KB Review Queue</h1>"
        "<table border='1'><thead><tr>"
        "<th>ID</th><th>OEM/Locale</th><th>Evidence</th><th>Telemetry</th><th>Gates</th>"
        f"</tr></thead><tbody>{''.join(items_html)}</tbody></table></body></html>"
    )
    return HTMLResponse(content=body)


class TeachUploadOut(BaseModel):
    recording_id: int
    destination_id: str
    steps_merged: int
    teach_recordings_count: int


@router.post("/teach", response_model=TeachUploadOut, status_code=status.HTTP_201_CREATED)
async def upload_teach_recording(
    body: TeachRecordingIn,
    admin_id: Annotated[str, Depends(require_admin_jwt)],
    db: AsyncSession = Depends(get_db),  # noqa: B008
) -> TeachUploadOut:
    try:
        res = await merge_teach_recording(db, body, teacher_id=admin_id)
    except ValueError as exc:
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_CONTENT,
            detail=str(exc),
        ) from exc
    await db.commit()
    return TeachUploadOut(
        recording_id=res.recording_id,
        destination_id=res.destination_id,
        steps_merged=res.steps_merged,
        teach_recordings_count=res.teach_recordings_count,
    )


class VerifyStepResultIn(BaseModel):
    step_index: int = Field(ge=1)
    step_type: str = "tap"
    passed: bool
    matched_selector: str | None = None
    error_reason: str | None = None


class VerifyResultsIn(BaseModel):
    destination_id: str = Field(min_length=1)
    package: str = Field(min_length=1)
    oem_family: str = "aosp"
    ui_locale: str = "en"
    app_version_code: int | None = None
    os_build: str | None = None
    passed: bool
    total_duration_ms: int = Field(default=0, ge=0)
    step_results: list[VerifyStepResultIn] = Field(default_factory=list)
    error_reason: str | None = None


class VerifyResultsOut(BaseModel):
    run_id: int
    destination_id: str
    passed: bool
    replay_pass_count: int
    replay_fail_count: int


@router.post(
    "/verify-results",
    response_model=VerifyResultsOut,
    status_code=status.HTTP_201_CREATED,
)
async def record_verify_results(
    body: VerifyResultsIn,
    _admin_id: Annotated[str, Depends(require_admin_jwt)],
    db: AsyncSession = Depends(get_db),  # noqa: B008
) -> VerifyResultsOut:
    import json as _json

    now = datetime.now(tz=UTC)
    run_row = NavVerifyRunRow(
        destination_id=body.destination_id,
        package=body.package,
        oem_family=body.oem_family.strip().lower(),
        ui_locale=body.ui_locale,
        app_version_code=body.app_version_code,
        os_build=body.os_build,
        passed=body.passed,
        total_duration_ms=body.total_duration_ms,
        step_results_json=_json.dumps([s.model_dump() for s in body.step_results]),
        error_reason=body.error_reason,
    )
    db.add(run_row)
    await db.flush()

    dest_row = (
        await db.execute(
            select(NavDestinationRow).where(
                NavDestinationRow.id == body.destination_id,
                NavDestinationRow.oem == body.oem_family.strip().lower(),
            )
        )
    ).scalars().first()
    if dest_row is None:
        dest_row = (
            await db.execute(
                select(NavDestinationRow).where(NavDestinationRow.id == body.destination_id)
            )
        ).scalars().first()

    pass_cnt = 0
    fail_cnt = 0
    if dest_row is not None:
        if body.passed:
            dest_row.replay_pass_count = (dest_row.replay_pass_count or 0) + 1
            dest_row.last_replay_at = now
            if body.app_version_code is not None:
                dest_row.verified_app_version_code = body.app_version_code
            if body.os_build:
                dest_row.verified_os_build = body.os_build
        else:
            dest_row.replay_fail_count = (dest_row.replay_fail_count or 0) + 1
        pass_cnt = dest_row.replay_pass_count
        fail_cnt = dest_row.replay_fail_count

        edge_rows = (
            await db.execute(
                select(NavEdgeRow).where(NavEdgeRow.app_id == dest_row.app_id)
            )
        ).scalars().all()
        for edge in edge_rows:
            if body.passed:
                edge.verified_count = (edge.verified_count or 0) + 1
                edge.last_verified = now
            else:
                edge.fail_count = (edge.fail_count or 0) + 1

    await db.commit()
    return VerifyResultsOut(
        run_id=run_row.id,
        destination_id=body.destination_id,
        passed=body.passed,
        replay_pass_count=pass_cnt,
        replay_fail_count=fail_cnt,
    )


@router.get("/packs")
async def get_memory_packs(
    package: str | None = None,
    if_none_match: str | None = Header(default=None),
    db: AsyncSession = Depends(get_db),  # noqa: B008
) -> Any:
    """Serve per-app offline Memory Packs (< 300 KB) with SHA-256 ETag & 304 support."""
    if not package:
        return {"packs": await list_pack_manifests(db)}

    pack, etag = await build_app_memory_pack(db, package=package)
    if if_none_match is not None:
        cleaned_req = if_none_match.strip().removeprefix("W/").strip().strip('"')
        cleaned_etag = etag.strip().strip('"')
        if cleaned_req == cleaned_etag:
            return Response(
                status_code=status.HTTP_304_NOT_MODIFIED,
                headers={"ETag": etag, "Cache-Control": "public, max-age=86400"},
            )

    import json as _json

    return Response(
        content=_json.dumps(pack, separators=(",", ":"), ensure_ascii=False),
        media_type="application/json",
        headers={"ETag": etag, "Cache-Control": "public, max-age=86400"},
    )


@router.get("/graph-subset", response_model=NavGraphSubset, deprecated=True)
async def get_nav_graph_subset(
    package: str,
    _install_id: Annotated[str, Depends(get_current_install_id)],
    version_range: str | None = None,
    oem: str | None = None,
    system_lang: str | None = None,
    db: AsyncSession = Depends(get_db),  # noqa: B008
) -> NavGraphSubset:
    """Deprecated alias of GET /v1/sessions/{id}/nav-graph (one release). Device JWT required."""
    subset = await build_nav_graph_subset(
        db,
        package=package,
        version_range=version_range,
        oem=oem,
        system_lang=system_lang,
    )
    if subset is None:
        return NavGraphSubset(package=package, nodes=[], edges=[])
    return subset
