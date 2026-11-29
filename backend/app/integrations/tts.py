"""Cloud neural TTS service with sha256(language + voice + text) object-storage cache."""
from __future__ import annotations

import base64
import hashlib
from dataclasses import dataclass
from pathlib import Path
from typing import Protocol

import httpx

from app.core.config import get_settings
from app.core.logging import get_logger

log = get_logger(__name__)


def tts_cache_key(language: str, voice: str, text: str) -> str:
    """Deterministic SHA-256 cache key over language + voice + text."""
    payload = f"{language.strip().lower()}:{voice.strip()}:{text.strip()}"
    return hashlib.sha256(payload.encode("utf-8")).hexdigest()


def reconcile_tts_language(text: str, language: str) -> str:
    """Ensure TTS language matches the actual script present in text (presence, not majority)."""
    low = language.strip().lower()
    has_tamil = any("\u0b80" <= ch <= "\u0bff" for ch in text)
    has_devanagari = any("\u0900" <= ch <= "\u097f" for ch in text)
    if low in ("ta", "ta_mixed", "ta-in") and has_tamil:
        return "ta"
    if low in ("hi", "hi-in") and has_devanagari:
        return "hi"
    if has_tamil:
        return "ta"
    if has_devanagari:
        return "hi"
    return "en"


def resolve_voice_for_language(language: str) -> tuple[str, str]:
    """Map Saarthi language codes (en, ta, hi, ta_mixed) to BCP-47 locale + neural voice ID."""
    settings = get_settings()
    low = language.strip().lower()
    if low in ("ta", "ta_mixed"):
        return "ta-IN", settings.tts_voice_ta
    if low == "hi":
        return "hi-IN", settings.tts_voice_hi
    return "en-IN", settings.tts_voice_en


class TtsProvider(Protocol):
    """Swappable cloud neural TTS synthesis provider."""

    async def synthesize(
        self, *, text: str, language_code: str, voice: str, speech_rate: float
    ) -> bytes: ...


class TtsCacheStorage(Protocol):
    """Object-storage / CDN cache interface for TTS audio artifacts."""

    def exists(self, cache_key: str) -> bool: ...

    def get_bytes(self, cache_key: str) -> bytes | None: ...

    def put_bytes(self, cache_key: str, audio_bytes: bytes) -> str: ...

    def public_url(self, cache_key: str) -> str: ...


class LocalObjectTtsCache:
    """Filesystem-backed object cache behind a configurable CDN base URL."""

    def __init__(self, cache_dir: Path, cdn_base_url: str) -> None:
        self._dir = cache_dir
        self._dir.mkdir(parents=True, exist_ok=True)
        self._cdn_base = cdn_base_url.rstrip("/")

    def _path(self, cache_key: str) -> Path:
        safe = "".join(ch for ch in cache_key if ch in "0123456789abcdef")
        return self._dir / f"{safe}.mp3"

    def exists(self, cache_key: str) -> bool:
        return self._path(cache_key).is_file()

    def get_bytes(self, cache_key: str) -> bytes | None:
        path = self._path(cache_key)
        if not path.is_file():
            return None
        return path.read_bytes()

    def put_bytes(self, cache_key: str, audio_bytes: bytes) -> str:
        path = self._path(cache_key)
        path.write_bytes(audio_bytes)
        return self.public_url(cache_key)

    def public_url(self, cache_key: str) -> str:
        return f"{self._cdn_base}/{cache_key}.mp3"


class GoogleCloudTtsProvider:
    """Google Cloud Text-to-Speech REST API client (v1/text:synthesize)."""

    def __init__(self, api_key: str) -> None:
        self._api_key = api_key

    async def synthesize(
        self, *, text: str, language_code: str, voice: str, speech_rate: float
    ) -> bytes:
        url = f"https://texttospeech.googleapis.com/v1/text:synthesize?key={self._api_key}"
        payload = {
            "input": {"text": text},
            "voice": {"languageCode": language_code, "name": voice},
            "audioConfig": {
                "audioEncoding": "MP3",
                "speakingRate": speech_rate,
            },
        }
        async with httpx.AsyncClient(timeout=5.0) as client:
            resp = await client.post(url, json=payload)
            resp.raise_for_status()
            data = resp.json()
        audio_b64 = str(data.get("audioContent", ""))
        if not audio_b64:
            raise RuntimeError("Empty audioContent from Google Cloud TTS")
        return base64.b64decode(audio_b64)


@dataclass
class TtsResult:
    cache_key: str
    audio_url: str
    cached: bool
    language: str
    voice: str
    speech_rate: float


class CloudNeuralTtsService:
    """Synthesizes neural TTS for EN/TA/HI and caches by sha256(language + voice + text)."""

    def __init__(self, provider: TtsProvider, cache: TtsCacheStorage) -> None:
        self._provider = provider
        self._cache = cache

    async def synthesize_or_cached(
        self,
        *,
        text: str,
        language: str = "en",
        voice: str | None = None,
        speech_rate: float | None = None,
    ) -> TtsResult:
        settings = get_settings()
        safe_lang = reconcile_tts_language(text, language)
        locale_code, default_voice = resolve_voice_for_language(safe_lang)
        chosen_voice = voice or default_voice
        chosen_rate = speech_rate if speech_rate is not None else settings.tts_speech_rate
        key = tts_cache_key(language, chosen_voice, text)

        if self._cache.exists(key):
            return TtsResult(
                cache_key=key,
                audio_url=self._cache.public_url(key),
                cached=True,
                language=language,
                voice=chosen_voice,
                speech_rate=chosen_rate,
            )

        audio_bytes = await self._provider.synthesize(
            text=text,
            language_code=locale_code,
            voice=chosen_voice,
            speech_rate=chosen_rate,
        )
        url = self._cache.put_bytes(key, audio_bytes)
        log.info("tts_synthesized", cache_key=key, language=language, bytes=len(audio_bytes))
        return TtsResult(
            cache_key=key,
            audio_url=url,
            cached=False,
            language=language,
            voice=chosen_voice,
            speech_rate=chosen_rate,
        )


_override_tts_service: CloudNeuralTtsService | None = None


def set_tts_service(service: CloudNeuralTtsService | None) -> None:
    """Override the process-wide TTS service (useful in tests)."""
    global _override_tts_service
    _override_tts_service = service


def get_tts_service() -> CloudNeuralTtsService:
    if _override_tts_service is not None:
        return _override_tts_service
    settings = get_settings()
    cache = LocalObjectTtsCache(
        Path(settings.tts_cache_dir),
        settings.tts_cdn_base_url,
    )
    provider = GoogleCloudTtsProvider(settings.gemini_api_key)
    return CloudNeuralTtsService(provider=provider, cache=cache)
