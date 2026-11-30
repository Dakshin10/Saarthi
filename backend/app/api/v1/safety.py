"""Safety configuration endpoint serving denylists for local on-device caching."""
from __future__ import annotations

from fastapi import APIRouter
from pydantic import BaseModel

from app.safety.policy import (
    _DENY_PACKAGES,
    REMOTE_ACCESS_PACKAGES,
    SENSITIVE_KEYWORDS,
)

router = APIRouter(prefix="/safety", tags=["safety"])


class SafetyConfigResponse(BaseModel):
    sensitive_packages: list[str]
    remote_access_packages: list[str]
    sensitive_keywords: list[str]


@router.get("/config", response_model=SafetyConfigResponse)
async def get_safety_config() -> SafetyConfigResponse:
    """Return sensitive & remote-access package denylists for local phone caching."""
    return SafetyConfigResponse(
        sensitive_packages=sorted(_DENY_PACKAGES),
        remote_access_packages=sorted(REMOTE_ACCESS_PACKAGES),
        sensitive_keywords=sorted(SENSITIVE_KEYWORDS),
    )
