"""Wispr Flow API integration — token minting and revocation."""
from __future__ import annotations

from typing import Any, cast

import httpx

from app.core.config import get_settings
from app.core.logging import get_logger

log = get_logger(__name__)


async def mint_client_token(install_id: str) -> dict[str, Any]:
    """
    Call Wispr generate_access_token with the org key.
    Returns ws_url, token, expires_at.
    Raises httpx.HTTPStatusError on failure.
    """
    settings = get_settings()
    async with httpx.AsyncClient(timeout=10.0) as client:
        resp = await client.post(
            f"{settings.wispr_base_url}/v1/token/generate",
            headers={"Authorization": f"Bearer {settings.wispr_org_key}"},
            json={
                "client_id": install_id,
                "duration": settings.wispr_token_duration_seconds,
            },
        )
        resp.raise_for_status()
        data = cast(dict[str, Any], resp.json())
        log.info("wispr_token_minted", install_id=install_id)
        return data


async def revoke_client_token(install_id: str) -> None:
    """Revoke all tokens for an install (called on DELETE /devices/me)."""
    settings = get_settings()
    async with httpx.AsyncClient(timeout=10.0) as client:
        try:
            resp = await client.post(
                f"{settings.wispr_base_url}/v1/token/revoke",
                headers={"Authorization": f"Bearer {settings.wispr_org_key}"},
                json={"client_id": install_id},
            )
            resp.raise_for_status()
            log.info("wispr_token_revoked", install_id=install_id)
        except Exception as exc:
            log.warning("wispr_revoke_failed", error_type=type(exc).__name__)
