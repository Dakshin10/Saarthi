"""Application configuration — values come from environment / .env file only."""
from __future__ import annotations

from pydantic import Field
from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_file=".env", env_file_encoding="utf-8", extra="ignore")

    # Database
    database_url: str = Field(description="Async Postgres DSN, e.g. postgresql+asyncpg://...")
    # Secrets
    wispr_org_key: str = Field(description="Wispr org-level API key — from Secret Manager in prod")
    groq_api_key: str = ""
    tts_api_key: str = ""
    # JWT
    jwt_secret: str = Field(description="HMAC secret for device JWTs")
    jwt_algorithm: str = "HS256"
    jwt_expire_days: int = 30
    # Wispr settings
    wispr_base_url: str = "https://platform-api.wisprflow.ai"
    wispr_token_duration_seconds: int = 900
    wispr_silence_commit_ms: int = 800
    # Rate limits
    wispr_daily_mint_cap: int = 60
    wispr_daily_audio_seconds_cap: int = 1200  # 20 min
    # Neural TTS & CDN cache
    tts_provider: str = "google_cloud"
    tts_cdn_base_url: str = "http://localhost:8000/v1/voice/tts"
    tts_cache_dir: str = ".tts_cache"
    tts_voice_en: str = "en-IN-Neural2-A"
    tts_voice_ta: str = "ta-IN-Neural2-A"
    tts_voice_hi: str = "hi-IN-Neural2-A"
    tts_speech_rate: float = 0.85
    # LLM provider & model tiers
    groq_base_url: str = "https://api.groq.com/openai/v1"
    groq_stt_model: str = "whisper-large-v3-turbo"
    stt_max_audio_bytes: int = 4_000_000
    llm_fast_model: str = "openai/gpt-oss-20b"
    llm_reasoning_model: str = "openai/gpt-oss-120b"
    llm_vision_model: str = "qwen/qwen3.8-27b"
    llm_fast_fallbacks: str = "openai/gpt-oss-120b,allam-2-7b"
    llm_reasoning_fallbacks: str = "openai/gpt-oss-20b"
    llm_vision_fallbacks: str = ""
    groq_model: str = "openai/gpt-oss-20b"
    groq_vision_model: str = "qwen/qwen3.8-27b"
    groq_temperature: float = 0.1
    llm_intent_timeout_seconds: float = 2.5
    llm_resolve_timeout_seconds: float = 3.0
    llm_plan_timeout_seconds: float = 5.0
    groq_plan_timeout_seconds: float = 5.0
    groq_resolve_timeout_seconds: float = 3.0
    live_agent_kb_threshold: float = 0.40
    auto_plan_threshold: float = 0.65
    confirm_threshold: float = 0.40
    live_agent_confidence_threshold: float = 0.55
    live_agent_cache_ttl_seconds: int = 3600
    fuzzy_fingerprint_threshold: float = 0.8
    vision_min_labeled_clickables: int = 3
    embedding_model: str = "embeddinggemma-300m"
    embedding_hf_model_id: str = "google/embeddinggemma-300m"
    embedding_dim: int = 768
    embedding_version: str = "2"
    embedding_timeout_seconds: float = 5.0
    hf_token: str = ""
    # Redis & Session State
    redis_enabled: bool = False
    redis_url: str = "redis://localhost:6379/0"
    session_state_ttl_seconds: int = 3600
    # OpenTelemetry
    otel_enabled: bool = True
    otel_service_name: str = "saarthi-backend"
    otel_exporter_otlp_endpoint: str | None = None
    # Misc
    app_env: str = "development"
    log_level: str = "INFO"


_settings: Settings | None = None


def get_settings() -> Settings:
    global _settings
    if _settings is None:
        _settings = Settings()  # type: ignore[call-arg]
    return _settings
