"""Device registration, consent, and deletion endpoints."""
from __future__ import annotations

import uuid
from typing import Annotated

from fastapi import APIRouter, Depends, status
from pydantic import BaseModel
from sqlalchemy import delete
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.auth import get_current_install_id, mint_device_jwt
from app.core.logging import get_logger
from app.db.database import get_db
from app.db.models import Install, Preference, TraceLogRow
from app.integrations.wispr import revoke_client_token

router = APIRouter(prefix="/devices", tags=["devices"])
log = get_logger(__name__)


class RegisterRequest(BaseModel):
    platform: str = "android"
    app_version: str
    android_sdk: int | None = None
    device_model: str | None = None
    oem_family: str | None = None
    os_skin: str | None = None
    os_build: str | None = None
    locale: str | None = None


class RegisterResponse(BaseModel):
    install_id: str
    device_token: str
    expires_at: str


class DeleteResponse(BaseModel):
    deleted: bool


@router.post(
    "/register", response_model=RegisterResponse, status_code=status.HTTP_201_CREATED
)
async def register(
    body: RegisterRequest,
    db: AsyncSession = Depends(get_db),  # noqa: B008
) -> RegisterResponse:
    install_id = f"inst_{uuid.uuid4().hex[:16]}"
    install = Install(
        install_id=install_id,
        app_version=body.app_version,
        android_sdk=body.android_sdk,
        device_model=body.device_model or body.oem_family,
        status="active",
    )
    db.add(install)
    prefs = Preference(install_id=install_id)
    db.add(prefs)
    await db.commit()

    token, expires = mint_device_jwt(install_id)
    log.info("device_registered", install_id=install_id)
    return RegisterResponse(
        install_id=install_id,
        device_token=token,
        expires_at=expires.isoformat(),
    )


@router.delete("/me", response_model=DeleteResponse)
@router.delete("/me/data", response_model=DeleteResponse)
async def delete_device(
    install_id: Annotated[str, Depends(get_current_install_id)],
    db: AsyncSession = Depends(get_db),  # noqa: B008
) -> DeleteResponse:
    await db.execute(delete(TraceLogRow).where(TraceLogRow.install_id == install_id))
    await db.execute(delete(Install).where(Install.install_id == install_id))
    await db.commit()
    await revoke_client_token(install_id)
    log.info("device_deleted", install_id=install_id)
    return DeleteResponse(deleted=True)
