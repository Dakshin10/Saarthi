"""Admin endpoints for reviewing and approving trace-promoted KB candidates (Phase 10)."""
from __future__ import annotations

from fastapi import APIRouter, Depends, HTTPException, status
from pydantic import BaseModel
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.db.database import get_db
from app.db.models import NavDestinationRow
from app.nav.promote import approve_candidate_destination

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
