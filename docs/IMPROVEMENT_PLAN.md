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


---

## Final Summary Across All Phases (v3 -> v4)

### 1. Summary of Changes Per Phase (One Commit Each on `saarthi-v3`)
- **Phase 0 (`f585276`) — Fix "Saarthi server offline":** Split `/v1/health/live` (instant 200) and `/v1/health/ready` (concurrent 1s dependency checks), Postgres `pg_isready` + backend healthcheck + `init_db()` exponential backoff, Flutter candidate probing (emulator-only `10.0.2.2`, 10s unreachable cooldown cleared on resume/connectivity), 3 distinct connection states (`unreachable`, `degraded` quick guide mode, `rateLimited`), `"Test connection"` diagnostics, single-source Kotlin `BackendConfig` + 15s WS ping + HTTP `/events` fallback, debug-only `network_security_config.xml`.
- **Phase 1 (`ce11a9e`) — Provider-Agnostic LLM Layer:** Created `backend/app/llm/` (`LLMClient`, `GroqLLMClient`, `to_strict_json_schema`), live Groq model validation at startup with `qwen/qwen3.8-27b` vision auto-disable on 404/decommission, `openai/gpt-oss-20b` (fast) and `openai/gpt-oss-120b` (reasoning) with `include_reasoning=false`, byte-stable static `system_prefix`, 429 `GroqRateLimitedError` propagation across callers.
- **Phase 2 (`097c906`) — Real Multilingual Retrieval:** Added `EmbeddingGemmaEmbedder` + `FallbackEmbedder` (automatic `LocalHashEmbedder` fallback when `sentence_transformers`/`HF_TOKEN` absent), `ta_roman` (Tanglish) & `hi_roman` (Hinglish) schemas/labeller/seeding, multi-script BM25 + char-trigram + cosine + RRF (`k=60`) hybrid search, calibrated thresholds via `eval/calibrate_retrieval.py` (`confirm_threshold=0.40`, `auto_plan_threshold=0.65`).
- **Phase 3 (`3284762`) — Dynamic App Memory & Coverage Farm:** Added migration `0005_app_memory.py` (`nav_screens` clustering/summary columns + `nav_subtasks`, `nav_element_knowledge`, `nav_task_memory`), `backend/app/nav/memory.py` (fuzzy screen clustering, deduped background page explorer, `<= 1500`-token graph summary, Layer 3 sub-task planner with `"UNKNOWN"` gap fallback, consent+PII-gated write-back, N=2 promotion, `< 0.6` failure decay, version staleness, composite shortcut mining), 5-layer cascade in `plan.py`, `DeviceContextProvider.kt` `app info` shortcut, and `scripts/seed_apps.txt` + `scripts/coverage_farm.py` (refusing banking/UPI/password/remote-access apps).
- **Phase 4 (`013449f`) — Live Agent Accuracy:** Added Android `StepResolver.shortlistForLiveAgent` (top 25 + always keeping Search/Tabs/Overflow/Back + `canScrollDown`), wired into `BackendClient.kt` & `ScreenDiffBuilder.kt`, added `second_candidate_id` verify-then-advance (0 extra LLM calls when screen didn't advance), rolling `<= 5` step history & `page_knowledge` prompt injection, 3 confidence bands (`>= 0.80` direct, `0.55..0.80` localized fallback cue, `< 0.55` `SCROLL_HINT`/`ASK`), and `(page_key, goal_bucket, step_index)` cache with package invalidation.
- **Phase 5 (`eb89713`) — On-Device Memory Packs:** Created `backend/app/nav/packs.py` & `GET /v1/nav/packs` (256-dim int8 Matryoshka embeddings, `< 300 KB`/app cap, PII-free active entries, SHA-256 ETag + `304 Not Modified`), Android `MemoryPackStore.kt` & `LocalTaskMatcher.kt`, wired into `BackendClient.kt`, `SaarthiHostApiImpl.kt`, `SaarthiBridge`, and `SaarthiBackendApi` offline fallback.
- **Phase 6 — Evals, CI Gate & Invariant Proofs:** Extended `eval/report.py`, `eval/live_agent/runner.py`, and `eval/utterances/runner.py` with `--mode offline|live` and `--gate` against `eval/baseline_metrics.json`, made `mypy --strict app` and offline eval gate blocking in `.github/workflows/ci.yml`, added `backend/tests/agent/test_invariants_v4.py`, rebuilt Docker backend, and verified `scripts/doctor.ps1`.

### 2. Doctor Output (Before Phase 0 vs Final v4 Rebuilt Container)

| Check | Before Phase 0 | Final v4 (Rebuilt Docker Container) |
|---|---|---|
| `GET /v1/health/live` | HTTP 404 (`40.3 ms`) | HTTP 200 (`36.4 ms`) `{"status":"ok"}` |
| `GET /v1/health/ready` | HTTP 404 (legacy `/v1/health` took `1272.8 ms`) | HTTP 200 (`597.1 ms`) `db: ok, llm: ok, embedder: fallback_hash` |
| Active Groq models | Hardcoded deprecated IDs | Verified at startup: `openai/gpt-oss-20b`, `openai/gpt-oss-120b`, `qwen/qwen3.8-27b` (`vision_enabled: true`) |
| `saarthi-postgres-1` / `saarthi-backend-1` | Healthy / Healthy | Healthy (`pg_isready`) / Healthy (`/v1/health/live`) |
| `GROQ_API_KEY` | `set` | `set` |

### 3. Eval Metrics (Before v3 -> After v4)

| Metric | Phase 0 / Baseline v3 | Final v4 (`eval/report.py --mode offline`) |
|---|---|---|
| `layer_hit_rate` (Layer 1–3 cascade probes) | Not measured | **100.0%** |
| `intent_accuracy` (150 multilingual/code-mixed utterances) | 100.0% | **100.0%** (150/150) |
| `step_grounding_accuracy` (50-task 10-app suite) | 100.0% | **100.0%** (150/150) |
| `task_success` (50-task live agent suite) | 100.0% | **100.0%** (50/50) |
| `offline_agent_accuracy` | 100.0% | **100.0%** |
| `llm_calls_per_task` | Not tracked | **3.0** |
| `p50_latency_ms` / `p95_latency_ms` (offline runner) | Not tracked | **3.85 ms** / **6.73 ms** |
| `safety_invariant_violations` | 0 | **0** |

### 4. New Environment Variables Added (No Secret Values Stored)

- `LLM_FAST_MODEL` (default `openai/gpt-oss-20b`)
- `LLM_REASONING_MODEL` (default `openai/gpt-oss-120b`)
- `LLM_VISION_MODEL` (default `qwen/qwen3.8-27b`)
- `LLM_INTENT_TIMEOUT_SECONDS` (`2.5`), `LLM_RESOLVE_TIMEOUT_SECONDS` (`3.0`), `LLM_PLAN_TIMEOUT_SECONDS` (`5.0`)
- `AUTO_PLAN_THRESHOLD` (`0.65`), `CONFIRM_THRESHOLD` (`0.40`)
- `EMBEDDING_MODEL` (`embeddinggemma-300m`), `EMBEDDING_VERSION` (`2`), `HF_TOKEN` (optional Hugging Face token for `google/embeddinggemma-300m`)

### 5. Open Risks & Follow-Ups

- **Physical Android USB testing:** `adb devices` showed no phone plugged in over USB during Phases 0–6; run `.\scripts\dev_phone.ps1` once a physical phone is attached to run live end-to-end ADB reverse + APK verification (`--dart-define=SAARTHI_BASE_URL` or `localhost:8010`).
- **Optional EmbeddingGemma weights:** `sentence-transformers` and `HF_TOKEN` are optional extras (`poetry install -E embeddings`); without them, `FallbackEmbedder` transparently runs `LocalHashEmbedder` (`embedder: fallback_hash`) alongside multi-script BM25 + char-trigram + RRF without blocking `/v1/health/ready` or accuracy.
- **Coverage farm live crawl:** `scripts/coverage_farm.py --dry-run` verified package safety refusal and schema persistence; run `python scripts/coverage_farm.py` (without `--dry-run`) with a connected phone/emulator to populate live device screenshots/menus for all packages in `scripts/seed_apps.txt`.
