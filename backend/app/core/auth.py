"""Device JWT authentication dependency."""
from __future__ import annotations

from datetime import UTC, datetime, timedelta
from typing import Annotated

from fastapi import Depends, Header, HTTPException, status
from jose import JWTError, jwt
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.config import get_settings
from app.core.errors import token_expired
from app.db.database import get_db
from app.db.models import Install


def mint_device_jwt(install_id: str) -> tuple[str, datetime]:
    settings = get_settings()
    now = datetime.now(tz=UTC)
    expires = now + timedelta(days=settings.jwt_expire_days)
    token = jwt.encode(
        {"sub": install_id, "iat": int(now.timestamp()), "exp": int(expires.timestamp())},
        settings.jwt_secret,
        algorithm=settings.jwt_algorithm,
    )
    return token, expires


def mint_admin_jwt(admin_id: str = "admin", *, expire_hours: int = 24) -> tuple[str, datetime]:
    settings = get_settings()
    now = datetime.now(tz=UTC)
    expires = now + timedelta(hours=expire_hours)
    token = jwt.encode(
        {
            "sub": admin_id,
            "scope": "admin",
            "iat": int(now.timestamp()),
            "exp": int(expires.timestamp()),
        },
        settings.jwt_secret,
        algorithm=settings.jwt_algorithm,
    )
    return token, expires


async def require_admin_jwt(
    authorization: Annotated[str | None, Header()] = None,
) -> str:
    if not authorization or not authorization.startswith("Bearer "):
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail="Missing admin Bearer token",
        )
    raw_token = authorization.removeprefix("Bearer ").strip()
    settings = get_settings()
    try:
        payload = jwt.decode(
            raw_token,
            settings.jwt_secret,
            algorithms=[settings.jwt_algorithm],
        )
    except JWTError as exc:
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail="Invalid or expired admin token",
        ) from exc

    sub = payload.get("sub")
    if payload.get("scope") != "admin" or not isinstance(sub, str) or not sub:
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail="Admin scope required",
        )
    return sub


async def get_current_install_id(
    authorization: Annotated[str | None, Header()] = None,
    db: AsyncSession = Depends(get_db),  # noqa: B008
) -> str:
    if not authorization or not authorization.startswith("Bearer "):
        raise token_expired("Missing Bearer token")
    raw_token = authorization.removeprefix("Bearer ").strip()
    settings = get_settings()
    try:
        payload = jwt.decode(
            raw_token,
            settings.jwt_secret,
            algorithms=[settings.jwt_algorithm],
        )
        install_id = payload.get("sub")
        if not isinstance(install_id, str) or not install_id:
            raise token_expired("Invalid token subject")
    except JWTError as exc:
        raise token_expired("Invalid or expired token") from exc

    result = await db.execute(
        select(Install.install_id).where(
            Install.install_id == install_id,
            Install.status == "active",
        )
    )
    if result.scalar_one_or_none() is None:
        raise token_expired("Install not active")
    return install_id


async def verify_ws_install_id(
    authorization: str | None,
    token: str | None,
    db: AsyncSession,
) -> str | None:
    """Authenticate a WebSocket connection from Bearer header or query token."""
    raw_token: str | None = None
    if authorization and authorization.startswith("Bearer "):
        raw_token = authorization.removeprefix("Bearer ").strip()
    elif token:
        raw_token = token.strip()
    if not raw_token:
        return None

    settings = get_settings()
    try:
        payload = jwt.decode(
            raw_token,
            settings.jwt_secret,
            algorithms=[settings.jwt_algorithm],
        )
        install_id = payload.get("sub")
        if not isinstance(install_id, str) or not install_id:
            return None
    except JWTError:
        return None

    result = await db.execute(
        select(Install.install_id).where(
            Install.install_id == install_id,
            Install.status == "active",
        )
    )
    return install_id if result.scalar_one_or_none() is not None else None
