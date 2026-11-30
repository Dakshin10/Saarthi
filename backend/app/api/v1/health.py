"""Health check endpoints — /live (process liveness) and /ready (concurrent dependency probes)."""
from __future__ import annotations

import asyncio
from typing import Any

import httpx
from fastapi import APIRouter, status
from fastapi.responses import JSONResponse
from sqlalchemy import text

from app.core.config import get_settings
from app.db.database import get_session_factory
from app.integrations.embedder import get_embedder_status
from app.llm.factory import get_llm_client

router = APIRouter(tags=["health"])

_HEALTH_CHECK_TIMEOUT_S = 1.0


async def _check_db() -> str:
    try:
        async def _ping() -> None:
            async with get_session_factory()() as session:
                await session.execute(text("SELECT 1"))

        await asyncio.wait_for(_ping(), timeout=_HEALTH_CHECK_TIMEOUT_S)
        return "ok"
    except Exception:
        return "down"


async def _check_llm() -> str:
    settings = get_settings()
    api_key = (settings.groq_api_key or "").strip()
    if not api_key or api_key == "dev-placeholder":
        return "missing_key"
    if settings.app_env == "test":
        return "skipped_test"

    state = await asyncio.wait_for(
        get_llm_client().validate_models(),
        timeout=_HEALTH_CHECK_TIMEOUT_S * 3,
    )
    return state.status


async def _check_wispr() -> str:
    settings = get_settings()
    if settings.app_env == "test":
        return "skipped_test"
    org_key = (settings.wispr_org_key or "").strip()
    if not org_key or org_key == "dev-placeholder":
        return "unconfigured"
    if not settings.wispr_base_url:
        return "unconfigured"
    try:
        async with httpx.AsyncClient(timeout=_HEALTH_CHECK_TIMEOUT_S) as client:
            resp = await client.head(settings.wispr_base_url)
            return "ok" if resp.status_code < 500 else "down"
    except Exception:
        return "down"


async def _check_tts() -> str:
    settings = get_settings()
    if settings.app_env == "test":
        return "skipped_test"
    tts_key = (settings.tts_api_key or "").strip()
    return "ok" if tts_key else "unconfigured"


async def _check_embedder() -> str:
    return get_embedder_status()


@router.get("/health/live", summary="Liveness probe")
async def health_live() -> dict[str, str]:
    """Fast process liveness check — performs zero DB or network calls."""
    return {"status": "ok"}


@router.get("/health/ready", summary="Readiness probe")
async def health_ready() -> JSONResponse:
    """Concurrent dependency check with 1s timeout per probe. 503 only when DB is down."""
    db_res, llm_res, wispr_res, tts_res, emb_res = await asyncio.gather(
        _check_db(),
        _check_llm(),
        _check_wispr(),
        _check_tts(),
        _check_embedder(),
    )
    checks: dict[str, str] = {
        "db": db_res,
        "llm": llm_res,
        "wispr": wispr_res,
        "tts": tts_res,
        "embedder": emb_res,
    }
    db_ok = db_res == "ok"
    degraded = db_ok and any(
        val not in ("ok", "skipped_test", "fallback_hash")
        for key, val in checks.items()
        if key != "db"
    )
    llm_state = get_llm_client().health_state()
    payload: dict[str, Any] = {
        "status": "down" if not db_ok else ("degraded" if degraded else "ok"),
        "degraded": degraded,
        "checks": checks,
        "models": llm_state.active_models,
        "vision_enabled": llm_state.vision_enabled,
    }
    code = status.HTTP_200_OK if db_ok else status.HTTP_503_SERVICE_UNAVAILABLE
    return JSONResponse(content=payload, status_code=code)


@router.get("/health", summary="Health check (alias of /ready)")
async def health() -> JSONResponse:
    """Backward-compatible alias for /v1/health/ready."""
    return await health_ready()
