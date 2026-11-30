# Saarthi AI — Configuration Reference

All backend and mobile configuration keys, defaults, and locations. Update this file whenever a new setting or environment variable is introduced.

---

## Backend Environment Variables (`backend/app/core/config.py`)

Loaded via `pydantic-settings` (`Settings`) from environment variables or `.env` (never commit `.env`; `.env.example` lists variable names).

| Variable | Default | Required | Purpose |
|---|---|---|---|
| `DATABASE_URL` | — | Yes | Async SQLAlchemy DSN (`postgresql+asyncpg://...`). Overridden to `sqlite+aiosqlite:///./test.db` when `APP_ENV=test` and URL contains `postgresql`. |
| `WISPR_ORG_KEY` | — | Yes | Organization-level Wispr Flow API key (Secret Manager in production; never shipped in APK). |
| `GROQ_API_KEY` | — | Yes | Groq API key for LLM calls (`ci-placeholder` triggers canned responses in `sessions.py`). |
| `TTS_API_KEY` | — | No | Optional dedicated Google Cloud TTS API key (falls back when absent). |
| `JWT_SECRET` | — | Yes | HMAC secret used to sign device JWTs (`HS256`). |
| `JWT_ALGORITHM` | `HS256` | No | JWT signing algorithm. |
| `JWT_EXPIRE_DAYS` | `30` | No | Device JWT lifetime in days. |
| `WISPR_BASE_URL` | `https://platform-api.wisprflow.ai` | No | Wispr Flow API base URL for `/v1/token/generate` and `/v1/token/revoke`. |
| `WISPR_TOKEN_DURATION_SECONDS` | `900` | No | Lifetime (seconds) of minted short-lived Wispr client tokens. |
| `WISPR_SILENCE_COMMIT_MS` | `800` | No | Silence duration (ms) before client auto-commits Wispr utterance. |
| `WISPR_DAILY_MINT_CAP` | `60` | No | Per-install daily limit on Wispr token mints. |
| `WISPR_DAILY_AUDIO_SECONDS_CAP` | `1200` | No | Per-install daily voice audio cap in seconds (20 minutes). |
| `TTS_PROVIDER` | `google_cloud` | No | Cloud neural TTS backend (`google_cloud` or swappable provider). |
| `TTS_CDN_BASE_URL` | `http://localhost:8000/v1/voice/tts` | No | CDN / object-storage base URL serving cached `<sha256>.mp3` TTS audio. |
| `TTS_CACHE_DIR` | `.tts_cache` | No | Local/object cache directory for synthesized TTS audio files. |
| `TTS_VOICE_EN` / `TA` / `HI` | `en-IN-Neural2-A` / `ta-IN-Neural2-A` / `hi-IN-Neural2-A` | No | Neural voice IDs per language. |
| `TTS_SPEECH_RATE` | `0.85` | No | Elderly-friendly slower speech rate (`0.5`–`1.5`). |
| `LLM_FAST_MODEL` | `openai/gpt-oss-20b` | No | Fast Groq text tier for intent classification and step disambiguation (`intent_node`, `resolve_node`). |
| `LLM_REASONING_MODEL` | `openai/gpt-oss-120b` | No | Reasoning Groq tier for structured multi-step planning (`plan_node`, `live_agent_node`, `labeller.py`). |
| `LLM_VISION_MODEL` | `qwen/qwen3.8-27b` | No | Vision Groq tier for Layer 3 / Circle-to-Ask screenshot understanding. |
| `LLM_FAST_FALLBACKS` / `LLM_REASONING_FALLBACKS` | `openai/gpt-oss-120b,allam-2-7b` / `openai/gpt-oss-20b` | No | Comma-separated fallback model IDs when the primary tier rate-limits or errors. |
| `GROQ_BASE_URL` | `https://api.groq.com/openai/v1` | No | Groq OpenAI-compatible API endpoint. |
| `GROQ_TEMPERATURE` | `0.1` | No | Sampling temperature for structured JSON LLM calls. |
| `LLM_INTENT_TIMEOUT_SECONDS` | `2.5` | No | Timeout (seconds) for fast-tier intent calls. |
| `LLM_RESOLVE_TIMEOUT_SECONDS` | `3.0` | No | Timeout (seconds) for step resolution calls. |
| `LLM_PLAN_TIMEOUT_SECONDS` | `5.0` | No | Timeout (seconds) for planning / labelling calls. |
| `LIVE_AGENT_KB_THRESHOLD` | `0.40` | No | Layer 1 KB search score threshold below which `live_agent_node` (Layer 2) takes over. |
| `AUTO_PLAN_THRESHOLD` | `0.65` | No | Confidence threshold above which a grounded KB plan starts without confirmation. |
| `CONFIRM_THRESHOLD` | `0.40` | No | Minimum KB similarity score to propose a confirmation plan. |
| `LIVE_AGENT_CONFIDENCE_THRESHOLD` | `0.55` | No | Minimum `LiveAgentDecision.confidence` before falling back to `ask_user`. |
| `LIVE_AGENT_CACHE_TTL_SECONDS` | `3600` | No | TTL (seconds) for cached `(package, app_version, fingerprint, goal_bucket)` live-agent decisions. |
| `EMBEDDING_MODEL` | `embeddinggemma-300m` | No | On-host embedding model ID (`HF` / lexical fallback in offline CI) recorded in `nav_destinations.embedding_model`. |
| `EMBEDDING_DIM` | `768` | No | Embedding vector output dimensionality (`output_dimensionality`, pgvector `VECTOR(dim)`). |
| `EMBEDDING_VERSION` | `2` | No | Logical embedding schema/corpus version recorded in `nav_destinations.embedding_version` for idempotent re-embedding. |
| `HF_TOKEN` | — | No | Optional Hugging Face token to download gated `google/embeddinggemma-300m` weights in production. |
| `EMBEDDING_TIMEOUT_SECONDS` | `5.0` | No | Timeout (seconds) per embedding / batch-embedding call. |
| `REDIS_ENABLED` | `false` | No | Enables Redis persistence for `SessionState`; defaults `false` (in-memory TTL store fallback). |
| `REDIS_URL` | `redis://localhost:6379/0` | No | Redis DSN when `REDIS_ENABLED=true`. |
| `SESSION_STATE_TTL_SECONDS` | `3600` | No | TTL (seconds) for Redis-backed `SessionState` entries, refreshed on every session turn. |
| `OTEL_ENABLED` | `true` | No | Enables OpenTelemetry tracing on session and WebSocket stream paths (no screen text or transcripts in spans). |
| `OTEL_SERVICE_NAME` | `saarthi-backend` | No | Service name attached to OpenTelemetry spans. |
| `OTEL_EXPORTER_OTLP_ENDPOINT` | `None` | No | Optional OTLP HTTP/gRPC endpoint for exporting OpenTelemetry spans in staging/production. |
| `APP_ENV` | `development` | No | Runtime mode (`development`, `test`, `production`). Controls `/docs` exposure, health external probes, and SQLite test fallback. |
| `LOG_LEVEL` | `INFO` | No | Python / structlog log verbosity. |

### Hardcoded Backend Constants (candidates for future config)
- `backend/app/safety/policy.py`: `_DENY_PACKAGES` (5 packages), `_HIGH_RISK_LABELS`, `REFUSE_INTENTS`.
- `backend/app/agent/nodes/recover.py`: `MAX_REPLANS_PER_TASK = 1`, `MAX_FAILURES_PER_STEP = 3`, `MAX_DIRECTIVES_PER_TASK = 25`.
- `backend/app/core/ratelimit.py`: `ANOMALY_MULTIPLIER = 3.0`, `MIN_MEDIAN_SECONDS_FLOOR = 60`.
- `backend/app/nav/planner.py`: `min_score = 0.45` in `plan_from_nav_kb`.
- `backend/app/core/config.py`: `FUZZY_FINGERPRINT_THRESHOLD = 0.8` (`fuzzy_fingerprint_threshold`).
- `backend/app/core/config.py`: `VISION_MIN_LABELED_CLICKABLES = 3` (`vision_min_labeled_clickables`).

---

## Mobile / Android Configuration

| Setting | Default | Location | Purpose |
|---|---|---|---|
| Backend candidate URLs | `http://10.0.2.2:8000`, `http://localhost:8000` | `mobile/lib/core/backend_api.dart` | Dev endpoints probed in order when registering a device and starting a session. |
| `minSdk` / `compileSdk` / `targetSdk` | `26` / `flutter.compileSdkVersion` / `flutter.targetSdkVersion` | `mobile/android/app/build.gradle.kts` | Android SDK targets (Java 17, Kotlin 2.2.20). |
| `android.enableJetifier` / `android.jetifier.ignorelist` | `true` / `bcprov-jdk18on` | `mobile/android/gradle.properties` | Excludes Java-25 multi-release `bcprov-jdk18on` jar from legacy Jetifier so `:app:lintDebug` succeeds. |
| `VAD` defaults | `energyThreshold=0.02f`, `noSpeechRepromptMs=6000`, `noSpeechStopMs=12000`, `endSilenceMs=1400`, `maxUtteranceMs=20000`, `minVoicedMs=300` | `mobile/android/app/src/main/kotlin/ai/saarthi/voice/Vad.kt` | Voice endpointing thresholds. |
| `SettleDetector` / `GuidanceConfig` | `SETTLE_QUIET_MS=350`, `SETTLE_CAP_MS=1500`, `SLOW_LOADING_MS=3000`, scaled by `accessibility_interactive_ui_timeout_ms` | `SettleDetector.kt`, `GuidanceConfig.kt` | On-device screen settle & slow-user grace delays. |
| `ScreenNormalizer.MAX_ELEMENTS` / `MAX_TEXT_LEN` | `60` / `80` (`GuidanceConfig.MAX_SCAN_NODES=600`) | `ScreenNormalizer.kt`, `GuidanceConfig.kt` | Snapshot element cap and per-field text length cap. |
| Sensitive package denylist & SafetyConfigCache | Seeded UPI/banking packages + remote `/v1/safety/config` refresh | `SaarthiAccessibilityService.kt`, `SafetyConfigCache.kt` | On-device sensitive screen & scam halt protection. |
