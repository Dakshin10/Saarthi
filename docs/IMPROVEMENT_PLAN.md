# Saarthi v3 -> v4 Improvement Plan

Branch: `saarthi-v3` (continuing cleanly with one commit per phase: `feat(phaseN): ...`)

## Baseline Diagnostics (Before Phase 0)
Observed directly from the workspace and Docker environment:
- **Docker containers (`docker compose ps`):**
  - `saarthi-postgres-1`: Up, healthy on `0.0.0.0:5432->5432/tcp`
  - `saarthi-backend-1`: Up, healthy on `0.0.0.0:8010->8000/tcp`
- **API keys:** `GROQ_API_KEY` in `.env` = `set` (never printed/logged).
- **Root causes of "Saarthi server offline" on physical phone:**
  1. `GET /v1/health` ran sequential external HTTP HEAD probes (`generativelanguage`/`api.groq.com` + `wisprflow.ai`) taking **1,272.8 ms**, while Flutter `SaarthiBackendApi._probeTimeout` was **500 ms**, causing timeouts even when the backend was healthy.
  2. `SaarthiBackendApi._defaultCandidates` put `http://10.0.2.2:8010` ahead of `localhost:8010` even on physical phones (over ADB reverse).
  3. Main `AndroidManifest.xml` set `android:usesCleartextTraffic="true"` globally rather than scoping cleartext to a debug-only `network_security_config.xml`.
  4. `SessionStreamClient` lacked an explicit HTTP `/v1/sessions/{id}/events` fallback when WebSocket was disconnected, and pinged every 20s instead of 15s.
  5. `SaarthiHostApi` / `MethodChannel` lacked `setBackendBaseUrl(String)` and `isEmulator()` so Kotlin and Flutter could diverge on base URLs.
- **Root causes of LLM failures:**
  - Querying live `GET https://api.groq.com/openai/v1/models` returned:
    `['allam-2-7b', 'canopylabs/orpheus-arabic-saudi', 'canopylabs/orpheus-v1-english', 'meta-llama/llama-prompt-guard-2-22m', 'meta-llama/llama-prompt-guard-2-86m', 'openai/gpt-oss-120b', 'openai/gpt-oss-20b', 'openai/gpt-oss-safeguard-20b', 'qwen/qwen3.8-27b', 'whisper-large-v3', 'whisper-large-v3-turbo']`.
  - `llama-3.3-70b-versatile` and `meta-llama/llama-4-scout-17b-16e-instruct` are decommissioned on this Groq account/tier.
- **ADB baseline:** `adb devices` showed no device attached at baseline (`error: no devices/emulators found`).
- **Test baseline:** `pytest` **126 passed**, `ruff check` clean, `mypy --strict app` clean (65 source files), Gradle `testDebugUnitTest` clean, `flutter test` **25 passed**, `flutter analyze` clean.

---

## Phase-to-File Implementation Map

### Phase 0: Fix "Saarthi server offline"
- Diagnostics & dev tooling: `scripts/doctor.ps1`, `scripts/doctor.sh`, `scripts/dev_phone.ps1`
- Backend health, startup & DB resilience: `backend/app/api/v1/health.py`, `backend/app/db/database.py`, `backend/app/main.py`, `docker-compose.yml`, `backend/Dockerfile`
- Flutter connectivity, degraded/rate-limit states & UI: `mobile/pigeons/saarthi.dart`, `mobile/lib/core/saarthi_bridge.dart`, `mobile/lib/core/backend_api.dart`, `mobile/lib/features/conversation/chat_screen.dart`, `mobile/lib/features/preferences/preferences_screen.dart`
- Android single source of truth, WS ping / HTTP fallback & debug cleartext: `mobile/android/app/src/main/kotlin/ai/saarthi/net/BackendConfig.kt`, `BackendClient.kt`, `SessionStreamClient.kt`, `bridge/SaarthiHostApiImpl.kt`, `accessibility/SaarthiAccessibilityService.kt`, `mobile/android/app/src/main/AndroidManifest.xml`, `mobile/android/app/src/debug/AndroidManifest.xml`, `mobile/android/app/src/debug/res/xml/network_security_config.xml`, `mobile/android/app/build.gradle.kts`
- Tests: `backend/tests/api/test_health.py`, `mobile/test/backend_api_test.dart`, `mobile/android/app/src/test/kotlin/ai/saarthi/net/SessionStreamTest.kt`

### Phase 1: Working LLM Layer
- Provider-agnostic LLM package: `backend/app/llm/__init__.py`, `types.py`, `schemas.py`, `client.py`, `groq.py`, `factory.py`
- Config & adapter: `backend/app/core/config.py`, `backend/app/integrations/groq_client.py`, `backend/app/main.py`
- Callers: `backend/app/agent/nodes/intent.py`, `plan.py`, `grounded_plan.py`, `live_agent.py`, `resolve.py`, `recover.py`, `vision_fallback.py`, `backend/app/nav/labeller.py`, `backend/app/api/v1/sessions.py`
- Env & CI: `.env.example`, `.env.prod.example`, `docker-compose.yml`, `.github/workflows/ci.yml`
- Tests: `backend/tests/llm/test_llm_client.py`

### Phase 2: Real Multilingual Retrieval
- EmbeddingGemma + automatic hash fallback: `backend/app/integrations/embedder.py`, `backend/app/core/config.py`, `backend/pyproject.toml`
- Hybrid pgvector + lexical RRF search & romanized variants: `backend/app/agent/schemas.py`, `backend/app/nav/search.py`, `backend/app/nav/labeller.py`
- Calibration & wiring: `eval/calibrate_retrieval.py`, `backend/app/agent/nodes/plan.py`
- Tests: `backend/tests/nav/test_hybrid_retrieval.py`

### Phase 3: Dynamic App Memory
- Schema & additive migration: `backend/app/db/alembic/versions/0005_app_memory.py`, `backend/app/db/models.py`, `backend/app/db/database.py`
- App Memory engine & planner cascade: `backend/app/nav/memory.py`, `backend/app/agent/nodes/plan.py`, `backend/app/api/v1/sessions.py`, `mobile/android/app/src/main/kotlin/ai/saarthi/device/DeviceContextProvider.kt`
- Coverage farm: `scripts/seed_apps.txt`, `scripts/coverage_farm.py`
- Tests: `backend/tests/nav/test_app_memory.py`

### Phase 4: Live Agent Accuracy
- On-device shortlist & scroll hints: `mobile/android/app/src/main/kotlin/ai/saarthi/resolve/StepResolver.kt`, `net/BackendClient.kt`, `accessibility/SaarthiAccessibilityService.kt`
- Backend stateful context, confidence bands, verify-then-advance & cache: `backend/app/agent/schemas.py`, `state.py`, `nodes/live_agent.py`
- Tests: `backend/tests/agent/test_live_agent_v4.py`, `mobile/android/app/src/test/kotlin/ai/saarthi/resolve/ShortlistTest.kt`

### Phase 5: On-Device Memory Packs
- Backend pack builder & ETag route: `backend/app/nav/packs.py`, `backend/app/api/v1/nav_admin.py`
- Android pack store & offline matcher: `mobile/android/app/src/main/kotlin/ai/saarthi/memory/MemoryPackStore.kt`, `LocalTaskMatcher.kt`, `net/BackendClient.kt`, `bridge/SaarthiHostApiImpl.kt`, `mobile/lib/core/saarthi_bridge.dart`, `mobile/lib/core/backend_api.dart`
- Tests: `backend/tests/nav/test_memory_packs.py`, `mobile/android/app/src/test/kotlin/ai/saarthi/memory/MemoryPackTest.kt`

### Phase 6: Evals, CI Gate, and Final Summary
- Eval harness & CI gate: `eval/report.py`, `eval/live_agent/runner.py`, `eval/utterances/runner.py`, `eval/baseline_metrics.json`, `.github/workflows/ci.yml`
- Invariant proofs: `backend/tests/agent/test_invariants_v4.py`
- Final summary tables & env var list appended to `docs/IMPROVEMENT_PLAN.md`

---

## Doctor Output (Before -> After Phase 0)

**Before Phase 0:**
```text
http://127.0.0.1:8010/v1/health      -> HTTP 200 (1272.8 ms) {"status":"ok","checks":{"db":"ok","groq":"ok","wispr":"ok"}}
http://127.0.0.1:8010/v1/health/live -> HTTP 404 (40.3 ms)
http://127.0.0.1:8010/v1/health/ready-> HTTP 404 (3.1 ms)
```

**After Phase 0:**
```text
http://127.0.0.1:8010/v1/health/live -> HTTP 200 (52.7 ms) {"status":"ok"}
http://127.0.0.1:8010/v1/health/ready-> HTTP 200 (754.8 ms) {"status":"degraded","degraded":true,"checks":{"db":"ok","llm":"ok","wispr":"unconfigured","tts":"unconfigured","embedder":"ok"}}
```


---

## Phase 2 Retrieval Calibration Curve (`eval/calibrate_retrieval.py`)

Measured over 26 multilingual / code-mixed / hard-negative test pairs (`en`, `ta`, `hi`, `ta_roman` Tanglish, `hi_roman` Hinglish) using hybrid `FallbackEmbedder` + multi-script BM25 + char-trigram + RRF (`k=60`):

| Threshold | TP | FP | Precision | Recall | F1 |
|---|---:|---:|---:|---:|---:|
| 0.30 | 18 | 2 | 0.900 | 1.000 | 0.947 |
| 0.35 | 18 | 1 | 0.947 | 1.000 | 0.973 |
| **0.40 (`confirm_threshold`)** | **18** | **0** | **1.000** | **1.000** | **1.000** |
| 0.50 | 17 | 0 | 1.000 | 0.944 | 0.971 |
| **0.65 (`auto_plan_threshold`)** | **17** | **0** | **1.000** | **0.944** | **0.971** |
| 0.70 | 15 | 0 | 1.000 | 0.833 | 0.909 |
| 0.80 | 14 | 0 | 1.000 | 0.778 | 0.875 |
