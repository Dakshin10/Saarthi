"""User preferences endpoints."""
from __future__ import annotations

from typing import Annotated

from fastapi import APIRouter, Depends
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.agent.schemas import Preferences
from app.core.auth import get_current_install_id
from app.db.database import get_db
from app.db.models import Preference

router = APIRouter(prefix="/preferences", tags=["preferences"])


@router.get("", response_model=Preferences)
async def get_preferences(
    install_id: Annotated[str, Depends(get_current_install_id)],
    db: AsyncSession = Depends(get_db),  # noqa: B008
) -> Preferences:
    res = await db.execute(
        select(Preference).where(Preference.install_id == install_id)
    )
    row = res.scalar_one_or_none()
    if row is None:
        return Preferences()
    return Preferences(
        language=row.language,  # type: ignore[arg-type]
        caption_script=row.caption_script,  # type: ignore[arg-type]
        speech_rate=row.speech_rate,
        guidance_mode=row.guidance_mode,  # type: ignore[arg-type]
        echo_enabled=row.echo_enabled,
        visual_fallback=row.visual_fallback,
        share_contact_names=row.share_contact_names,
        consent_trace=row.consent_trace,
    )


@router.put("", response_model=Preferences)
async def update_preferences(
    body: Preferences,
    install_id: Annotated[str, Depends(get_current_install_id)],
    db: AsyncSession = Depends(get_db),  # noqa: B008
) -> Preferences:
    res = await db.execute(
        select(Preference).where(Preference.install_id == install_id)
    )
    row = res.scalar_one_or_none()
    if row is None:
        row = Preference(install_id=install_id)
        db.add(row)

    row.language = body.language
    row.caption_script = body.caption_script
    row.speech_rate = body.speech_rate
    row.guidance_mode = body.guidance_mode
    row.echo_enabled = body.echo_enabled
    row.visual_fallback = body.visual_fallback
    row.share_contact_names = body.share_contact_names
    row.consent_trace = body.consent_trace
    await db.commit()
    return body
