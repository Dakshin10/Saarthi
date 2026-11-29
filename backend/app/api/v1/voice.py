"""Voice token minting endpoint with per-install daily rate limits."""
from __future__ import annotations

from datetime import UTC, datetime, timedelta
from typing import Annotated

from fastapi import APIRouter, Depends
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.agent.schemas import VoiceLimits, VoiceToken
from app.core.auth import get_current_install_id
from app.core.config import get_settings
from app.core.errors import rate_limited, upstream_unavailable
from app.core.logging import get_logger
from app.db.database import get_db
from app.db.models import UsageVoice
from app.integrations.wispr import mint_client_token

router = APIRouter(prefix="/voice", tags=["voice"])
log = get_logger(__name__)


@router.post("/token", response_model=VoiceToken)
async def mint_voice_token(
    install_id: Annotated[str, Depends(get_current_install_id)],
    db: AsyncSession = Depends(get_db),  # noqa: B008
) -> VoiceToken:
    """
    Calls Wispr generate_access_token with org key from config.
    Rate-limited: 60 mints/day, 20 min (1200 s) audio/day per install.
    """
    settings = get_settings()
    today = datetime.now(tz=UTC).strftime("%Y-%m-%d")

    result = await db.execute(
        select(UsageVoice).where(
            UsageVoice.install_id == install_id,
            UsageVoice.day == today,
        )
    )
    usage = result.scalar_one_or_none()
    if usage is None:
        usage = UsageVoice(
            install_id=install_id, day=today, seconds=0, utterances=0, token_mints=0
        )
        db.add(usage)

    if usage.token_mints >= settings.wispr_daily_mint_cap:
        log.warning("voice_mint_rate_limited", install_id=install_id)
        raise rate_limited("Daily voice token mint limit reached")

    if usage.seconds >= settings.wispr_daily_audio_seconds_cap:
        log.warning("voice_audio_rate_limited", install_id=install_id)
        raise rate_limited("Daily voice audio limit reached")

    try:
        wispr_data = await mint_client_token(install_id)
    except Exception as exc:
        log.error("wispr_mint_failed", error_type=type(exc).__name__)
        raise upstream_unavailable("Wispr token mint failed") from exc

    usage.token_mints += 1
    await db.commit()

    remaining_s = max(0, settings.wispr_daily_audio_seconds_cap - usage.seconds)
    default_exp = (
        datetime.now(tz=UTC) + timedelta(seconds=settings.wispr_token_duration_seconds)
    ).isoformat()

    return VoiceToken(
        provider="wispr",
        ws_url=str(
            wispr_data.get(
                "ws_url", "wss://platform-api.wisprflow.ai/api/v1/dash/client_ws"
            )
        ),
        token=str(wispr_data["token"]),
        expires_at=str(wispr_data.get("expires_at", default_exp)),
        languages=["ta", "en", "hi"],
        limits=VoiceLimits(max_utterance_s=20, remaining_daily_s=remaining_s),
    )
