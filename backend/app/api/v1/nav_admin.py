"""Admin endpoints for reviewing and approving trace-promoted KB candidates (Phase 10)."""
from __future__ import annotations

from datetime import UTC, datetime
from typing import Annotated, Any

from fastapi import APIRouter, Depends, Header, HTTPException, Response, status
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.auth import require_admin_jwt
from app.db.database import get_db
from app.db.models import NavDestinationRow, NavEdgeRow, NavVerifyRunRow
from app.nav.packs import build_app_memory_pack, list_pack_manifests
from app.nav.promote import approve_candidate_destination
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


@router.get("/candidates", response_model=list[CandidateDestinationOut])
async def list_candidate_destinations(
    db: AsyncSession = Depends(get_db),  # noqa: B008
) -> list[CandidateDestinationOut]:
    res = await db.execute(
        select(NavDestinationRow).where(NavDestinationRow.needs_review.is_(True))
    )
    return [
        CandidateDestinationOut(
            id=r.id,
            package=r.package,
            version_range=r.version_range,
            oem=r.oem,
            screen_signature=r.screen_signature,
            breadcrumb=r.breadcrumb,
            needs_review=r.needs_review,
        )
        for r in res.scalars().all()
    ]


@router.post("/candidates/{dest_id}/approve", response_model=CandidateDestinationOut)
async def approve_candidate(
    dest_id: str,
    db: AsyncSession = Depends(get_db),  # noqa: B008
) -> CandidateDestinationOut:
    dest = await approve_candidate_destination(db, dest_id)
    if dest is None:
        raise HTTPException(
            status_code=status.HTTP_404_NOT_FOUND,
            detail="Candidate destination not found",
        )
    await db.commit()
    return CandidateDestinationOut(
        id=dest.id,
        package=dest.package,
        version_range=dest.version_range,
        oem=dest.oem,
        screen_signature=dest.screen_signature,
        breadcrumb=dest.breadcrumb,
        needs_review=dest.needs_review,
    )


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
            status_code=status.HTTP_422_UNPROCESSABLE_ENTITY,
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
