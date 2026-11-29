"""Health check endpoint — checks DB, Gemini, and Wispr reachability."""
from __future__ import annotations

import httpx
from fastapi import APIRouter, status
from fastapi.responses import JSONResponse
from sqlalchemy import text

from app.api.v1.sessions import get_canned_fallback_count
from app.core.config import get_settings
from app.db.database import get_session_factory

router = APIRouter(tags=["health"])


async def _check_url(url: str) -> str:
    try:
        async with httpx.AsyncClient(timeout=2.0) as client:
            resp = await client.head(url)
            return "ok" if resp.status_code < 500 else f"http_{resp.status_code}"
    except Exception as exc:
        return f"unreachable: {type(exc).__name__}"


@router.get("/health", summary="Health check")
async def health() -> JSONResponse:
    settings = get_settings()
    checks: dict[str, str] = {}

    # DB check
    try:
        async with get_session_factory()() as session:
            await session.execute(text("SELECT 1"))
        checks["db"] = "ok"
    except Exception as exc:
        checks["db"] = f"error: {type(exc).__name__}"

    # Skip external network probes in test env
    if settings.app_env == "test":
        checks["gemini"] = "skipped_test"
        checks["wispr"] = "skipped_test"
    else:
        checks["gemini"] = await _check_url("https://generativelanguage.googleapis.com")
        checks["wispr"] = await _check_url(settings.wispr_base_url)

    db_ok = checks["db"] == "ok"
    code = status.HTTP_200_OK if db_ok else status.HTTP_503_SERVICE_UNAVAILABLE
    return JSONResponse(
        content={
            "status": "ok" if db_ok else "degraded",
            "checks": checks,
            "canned_fallback_count": get_canned_fallback_count(),
        },
        status_code=code,
    )
