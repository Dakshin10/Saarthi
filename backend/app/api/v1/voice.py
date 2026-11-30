"""Voice token minting endpoint with per-install daily rate limits."""
from __future__ import annotations

from datetime import UTC, datetime, timedelta
from pathlib import Path
from typing import Annotated

from fastapi import APIRouter, Depends, HTTPException, Request, Response
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.agent.schemas import VoiceLimits, VoiceToken
from app.core.auth import get_current_install_id
from app.core.config import get_settings
from app.core.errors import rate_limited, upstream_unavailable
from app.core.logging import get_logger
from app.db.database import get_db
from app.db.models import UsageVoice
from app.integrations.groq_stt import SttUnavailableError, transcribe_wav
from app.integrations.tts import LocalObjectTtsCache, get_tts_service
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
                "ws_url", "wss://platform-api.wisprflow.ai/api/v1/dash/ws"
            )
        ),
        token=str(wispr_data["token"]),
        expires_at=str(wispr_data.get("expires_at", default_exp)),
        languages=["ta", "hi", "en"],
        limits=VoiceLimits(max_utterance_s=20, remaining_daily_s=remaining_s),
    )


class TtsSynthesizeRequest(BaseModel):
    text: str = Field(min_length=1, max_length=300)
    language: str = "en"
    voice: str | None = None
    speech_rate: float | None = Field(default=None, ge=0.5, le=1.5)


class TtsSynthesizeResponse(BaseModel):
    cache_key: str
    audio_url: str
    cached: bool
    language: str
    voice: str
    speech_rate: float


@router.post("/tts", response_model=TtsSynthesizeResponse)
async def synthesize_tts(
    body: TtsSynthesizeRequest,
    _install_id: Annotated[str, Depends(get_current_install_id)],
) -> TtsSynthesizeResponse:
    """Synthesize or return CDN-cached neural TTS audio URL."""
    service = get_tts_service()
    try:
        res = await service.synthesize_or_cached(
            text=body.text,
            language=body.language,
            voice=body.voice,
            speech_rate=body.speech_rate,
        )
    except Exception as exc:
        log.error("tts_synthesis_failed", error_type=type(exc).__name__)
        raise upstream_unavailable("TTS synthesis failed") from exc
    return TtsSynthesizeResponse(
        cache_key=res.cache_key,
        audio_url=res.audio_url,
        cached=res.cached,
        language=res.language,
        voice=res.voice,
        speech_rate=res.speech_rate,
    )


@router.get("/tts/{cache_key}.mp3")
async def get_cached_tts_audio(cache_key: str) -> Response:
    """Serve cached neural TTS MP3 bytes with immutable CDN cache headers."""
    settings = get_settings()
    cache = LocalObjectTtsCache(Path(settings.tts_cache_dir), settings.tts_cdn_base_url)
    audio = cache.get_bytes(cache_key)
    if audio is None:
        raise HTTPException(status_code=404, detail="TTS clip not found")
    return Response(
        content=audio,
        media_type="audio/mpeg",
        headers={"Cache-Control": "public, max-age=31536000, immutable"},
    )


class TranscribeResponse(BaseModel):
    text: str
    language: str | None = None


_WAV_HEADER_BYTES = 44
_PCM16_MONO_16K_BYTES_PER_S = 32_000


@router.post("/transcribe", response_model=TranscribeResponse)
async def transcribe_voice(
    request: Request,
    install_id: Annotated[str, Depends(get_current_install_id)],
    language: str | None = None,
) -> TranscribeResponse:
    """
    Speech-to-text via Groq Whisper. Body: raw WAV bytes (16 kHz mono PCM16).
    Audio is forwarded to Groq and never stored by Saarthi.
    """
    settings = get_settings()
    audio = await request.body()
    if len(audio) <= _WAV_HEADER_BYTES or audio[:4] != b"RIFF":
        raise HTTPException(status_code=400, detail="Body must be a WAV clip")
    if len(audio) > settings.stt_max_audio_bytes:
        raise HTTPException(status_code=413, detail="Audio clip too long")
    try:
        result = await transcribe_wav(audio, language=language)
    except SttUnavailableError as exc:
        raise upstream_unavailable("Speech-to-text unavailable") from exc
    seconds = (len(audio) - _WAV_HEADER_BYTES) / _PCM16_MONO_16K_BYTES_PER_S
    log.info("voice_transcribed", install_id=install_id, seconds=round(seconds, 1),
             chars=len(result.text))
    return TranscribeResponse(text=result.text, language=result.language)
