# Saarthi AI v2 — Engineering Progress Log

Branch: `feat/saarthi-v2` (branched from `main` at `d67e16b`)

---

## Phase 0 — Audit and baseline
- **Date:** 2026-11-29
- **Summary:**
  - Created branch `feat/saarthi-v2` and audited the full repository across Flutter (`mobile/lib/`), Android native (`mobile/android/app/src/main/kotlin/ai/saarthi/` & debug crawler), schemas (`docs/schemas/`, `scripts/gen_models.py`), and FastAPI/LangGraph backend (`backend/app/`).
  - Wrote [docs/AUDIT.md](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/docs/AUDIT.md) comparing actual code vs. target architecture and verifying the 4 audit claims (`text-embedding-004` usage, local sensitive-screen detection without `FLAG_SECURE`, offline plan reachability vs. unwired voice input, REST-only transport).
  - Created [docs/CONFIG.md](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/docs/CONFIG.md) documenting backend env vars, hardcoded constants, and mobile defaults.
  - Fixed trivial baseline breakages to reach 100% green across backend, Flutter, and Android unit tests + lint.
- **Files touched:**
  - `docs/AUDIT.md` (new)
  - `docs/CONFIG.md` (new)
  - `docs/PROGRESS.md` (new)
  - `eval/REPORT.md` (refreshed via `python eval/report.py`)
  - `mobile/android/gradle.properties` (`android.jetifier.ignorelist=bcprov-jdk18on`)
  - `mobile/android/app/build.gradle.kts` (`lint { disable += "PropertyEscape" }`)
  - `mobile/android/app/src/main/kotlin/ai/saarthi/screen/Redactor.kt` (fixed `UPI_REGEX` lookahead so emails are not half-masked)
  - `mobile/android/app/src/main/kotlin/ai/saarthi/voice/VoiceController.kt` (handled `SecurityException` and `MissingPermission` lint on `AudioRecord`)
- **Tests / Verification:**
  - Backend: `python -m ruff check .` (PASS), `python -m mypy app` (PASS, 46 files), `python -m pytest --tb=short -q` (59 passed)
  - Secrets & Eval: `python scripts/check_secrets.py` (PASS), `python eval/report.py` (70/70, 100.0%)
  - Flutter: `flutter --no-version-check analyze` (PASS), `flutter --no-version-check test` (10 passed)
  - Android: `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug --no-daemon` (20 unit tests passed, lint PASS)
- **Open issues (carried to Phases 1–13):**
  - `text-embedding-004` is hardcoded in `backend/app/integrations/gemini.py` (retired Jan 2026) -> **Phase 1**.
  - Deprecated `google.generativeai` SDK in `backend/app/integrations/gemini.py` and `gemini-3.5-flash-lite` default -> **Phase 1 / LLM phases**.
  - All backend transport is REST per call; session state is DB/in-memory without Redis or WebSocket stream -> **Phase 2**.
  - Voice input path is not wired between `MainActivity` / Flutter and `VoiceController` / `WisprStreamer` -> **Phase 3**.
  - No `alembic` configuration exists yet under `backend/` -> resolved in Phase 1.
  - `mobile/lib/core/backend_api.dart` had pre-existing formatting-only diff left out of Phase 0 changes.

---

## Phase 1 — Embedding migration
- **Date:** 2026-11-29
- **Summary:**
  - Configured `EMBEDDING_MODEL=gemini-embedding-2`, `EMBEDDING_DIM=768`, `EMBEDDING_VERSION=1`, and `EMBEDDING_TIMEOUT_SECONDS=5.0` in [backend/app/core/config.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/core/config.py), [.env.example](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/.env.example), and [docs/CONFIG.md](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/docs/CONFIG.md).
  - Introduced swappable `Embedder` protocol + `GeminiEmbedder` on the `google-genai` SDK (with L2 normalization for MRL 768-d vectors, multi-item `UserContent` batching, and HTTP 429 `GeminiRateLimitedError`) in [backend/app/integrations/embedder.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/integrations/embedder.py) and removed all references to `text-embedding-004` from [backend/app/integrations/gemini.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/integrations/gemini.py).
  - Added `embedding_model` and `embedding_version` columns + `idx_nav_destinations_emb_model` index to `NavDestinationRow` ([backend/app/db/models.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/db/models.py)) and [backend/app/db/migrations/0002_nav_kb.sql](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/db/migrations/0002_nav_kb.sql), updated `EmbeddingVector` to resolve configured dimensions lazily so SQLite CI & Alembic work cleanly without `.env`, and added Alembic config + revisions (`0001_baseline`, `0002_embedding_versioning`).
  - Updated `search_destinations` ([backend/app/nav/search.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/nav/search.py)) to compare vectors only when `embedding_model == active_model` and dimensions match, keeping 0.85 vector + 0.15 lexical scoring and HTTP 429 lexical fallback.
  - Updated `upsert_nav_destination` ([backend/app/nav/importer.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/nav/importer.py)) to store model/version metadata, and implemented idempotent, resumable batch re-embedding with 429 exponential backoff in [backend/app/nav/reembed.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/nav/reembed.py) and [scripts/reembed.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/scripts/reembed.py).
- **Files touched:**
  - `.env.example`, `docs/CONFIG.md`, `docs/PROGRESS.md`, `backend/pyproject.toml`
  - `backend/alembic.ini`, `backend/app/db/alembic/{env.py,script.py.mako,versions/0001_baseline.py,versions/0002_embedding_versioning.py}`
  - `backend/app/core/config.py`, `backend/app/db/models.py`, `backend/app/db/migrations/0002_nav_kb.sql`
  - `backend/app/integrations/{embedder.py,gemini.py}`
  - `backend/app/nav/{importer.py,reembed.py,search.py}`, `scripts/reembed.py`
  - `backend/tests/nav/{test_nav_phase1.py,test_embedding_migration.py}`
- **Tests / Verification:**
  - Backend: `python -m ruff check . ../scripts/reembed.py` (PASS), `python -m mypy app` (PASS, 51 files), `python -m pytest --tb=short -q` (66 passed; 7 new tests in `test_embedding_migration.py`)
  - Secrets & ref check: `check_secrets.py` (PASS), zero remaining code/config references to `text-embedding-004`
  - Flutter: `flutter --no-version-check analyze` (PASS), `flutter --no-version-check test` (10 passed)
  - Android: `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug --no-daemon` (20 unit tests passed, lint PASS)
- **Open issues:**
  - `call_gemini_structured` in `gemini.py` still uses `google.generativeai` until structured LLM prompt/vision upgrades in later phases (causes 1 deprecation warning in `test_intent.py`).
  - `gemini-3.5-flash-lite` default remains until LLM agent/planner phases verify and upgrade the generative model ID.

---

## Phase 2 — Cloud transport and session state
- **Date:** 2026-11-29
- **Summary:**
  - Defined `ScreenDiff` and all 10 WebSocket stream message types (`utterance`, `screen_snapshot`, `screen_diff`, `tap_observed`, `step_directive`, `plan`, `speak`, `halt`, `ack`, `error`) in [docs/schemas/SessionStream.json](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/docs/schemas/SessionStream.json), updated [scripts/gen_models.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/scripts/gen_models.py), and regenerated Pydantic v2 (`schemas.py`) and Kotlin (`Models.kt`) models.
  - Added persistent WebSocket stream endpoint `GET /v1/sessions/{session_id}/stream` in [backend/app/api/v1/sessions.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/api/v1/sessions.py) with Bearer/token auth (`verify_ws_install_id`), sequence deduplication, `screen_diff` reconstruction + `SNAPSHOT_RESYNC_REQUIRED` fallback, and full compatibility with existing REST endpoints.
  - Added Redis-backed `SessionStateStore` with sliding TTL (`REDIS_URL`, `SESSION_STATE_TTL_SECONDS`) and in-memory TTL fallback for tests in [backend/app/agent/session_store.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/agent/session_store.py) so sessions survive server restarts and reconnects.
  - Added Android `ScreenDiffBuilder` and `SessionStreamClient` ([mobile/android/app/src/main/kotlin/ai/saarthi/net/SessionStreamClient.kt](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/mobile/android/app/src/main/kotlin/ai/saarthi/net/SessionStreamClient.kt)) sending full `RedactedSnapshot` on screen changes, compact `screen_diff` on content updates, and exponential-backoff WebSocket resume by `session_id`.
  - Added PII-safe OpenTelemetry tracing (`OTEL_ENABLED`, `OTEL_SERVICE_NAME`, `OTEL_EXPORTER_OTLP_ENDPOINT`) in [backend/app/core/tracing.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/core/tracing.py) with strict attribute allowlisting (zero transcripts or screen text in spans).
  - Added India-region (`asia-south1`, Mumbai) deployment config in [backend/Dockerfile](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/Dockerfile), [.env.prod.example](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/.env.prod.example), and [docs/DEPLOY.md](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/docs/DEPLOY.md), and updated [docs/CONFIG.md](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/docs/CONFIG.md).
- **Files touched:**
  - `docs/schemas/SessionStream.json`, `scripts/gen_models.py`, `backend/app/agent/schemas.py`, `mobile/android/app/src/main/kotlin/ai/saarthi/net/model/Models.kt`
  - `backend/app/core/{config.py,auth.py,tracing.py}`, `backend/app/agent/session_store.py`, `backend/app/api/v1/sessions.py`, `backend/app/main.py`
  - `mobile/android/app/src/main/kotlin/ai/saarthi/net/{ScreenDiffBuilder.kt,SessionStreamClient.kt}`
  - `backend/Dockerfile`, `.env.example`, `.env.prod.example`, `backend/pyproject.toml`, `docs/{CONFIG.md,DEPLOY.md,PROGRESS.md}`
  - `backend/tests/contract/test_schemas.py`, `backend/tests/api/test_ws_stream.py`, `mobile/android/app/src/test/kotlin/ai/saarthi/net/SessionStreamTest.kt`
- **Tests / Verification:**
  - Backend: `python -m ruff check .` (PASS), `python -m mypy app` (PASS, 53 files), `python -m pytest --tb=short -q` (70 passed, including full WhatsApp font-size WebSocket disconnect/resume & OTel span safety test)
  - Flutter: `flutter --no-version-check analyze` (PASS), `flutter --no-version-check test` (10 passed)
  - Android: `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug --no-daemon` (23 unit tests passed including 3 new `SessionStreamTest` tests, lint PASS)
- **Open issues:**
  - `SaarthiAccessibilityService` still keeps its REST recovery path until Plan-Ahead execution (Phase 5) wires `SessionStreamClient` into live guidance events.

---

## Phase 3 — Voice pipeline
- **Date:** 2026-11-29
- **Summary:**
  - Added swappable `SpeechRecognizer` interface ([SpeechRecognizer.kt](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/mobile/android/app/src/main/kotlin/ai/saarthi/voice/SpeechRecognizer.kt)) and energy-based `SilenceCommitDetector` ([SilenceCommitDetector.kt](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/mobile/android/app/src/main/kotlin/ai/saarthi/voice/SilenceCommitDetector.kt), default ~800 ms) integrated into [WisprStreamer.kt](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/mobile/android/app/src/main/kotlin/ai/saarthi/voice/WisprStreamer.kt), plus manual `commitNow()` and a visible "Done" tap target in [chat_screen.dart](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/mobile/lib/features/conversation/chat_screen.dart).
  - Verified Wispr Flow client-auth WebSocket (`?client_key=Bearer%20<JWT>`) and `context` dictionary (`app.name`, `app.type="ai"`, `dictionary_context` for redacted UI labels) and wired both into `WisprStreamer` and `/v1/voice/token`.
  - Added fast-path quick-reply parsing (`aama`, `illa`, `haan`, `nahin`, `yes`, `no`, `repeat`, `stop`) in both [ControlGrammar.kt](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/mobile/android/app/src/main/kotlin/ai/saarthi/voice/ControlGrammar.kt) and [backend/app/agent/nodes/intent.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/agent/nodes/intent.py) skipping LLM calls.
  - Implemented cloud neural TTS (`TtsProvider` + `TtsCacheStorage`) keyed by `sha256(language + voice + text)` behind CDN URLs in [backend/app/integrations/tts.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/integrations/tts.py) and `/v1/voice/tts` endpoints ([backend/app/api/v1/voice.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/api/v1/voice.py)), plus Android `TtsSpeaker` cached URL playback with Android TTS fallback (`0.85f` speech rate) and barge-in stop.
  - Added offline connectivity detection (`OfflinePromptPlayer.kt`, `ACCESS_NETWORK_STATE`), bundled pre-recorded `offline_{en,ta,hi}.wav` clips, and large tappable offline plan cards in [chat_screen.dart](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/mobile/lib/features/conversation/chat_screen.dart).
- **Files touched:**
  - `backend/app/core/config.py`, `backend/app/integrations/tts.py`, `backend/app/api/v1/voice.py`, `backend/app/agent/nodes/intent.py`, `backend/app/agent/prompts/messages.py`, `.env.example`, `docs/{CONFIG.md,PROGRESS.md}`
  - `mobile/android/app/src/main/AndroidManifest.xml`, `mobile/android/app/src/main/res/raw/offline_{en,ta,hi}.wav`
  - `mobile/android/app/src/main/kotlin/ai/saarthi/voice/{SpeechRecognizer.kt,SilenceCommitDetector.kt,WisprStreamer.kt,ControlGrammar.kt,TtsSpeaker.kt,OfflinePromptPlayer.kt}`, `mobile/android/app/src/main/kotlin/ai/saarthi/bridge/SaarthiHostApiImpl.kt`
  - `mobile/lib/core/{saarthi_bridge.dart,backend_api.dart}`, `mobile/lib/features/conversation/chat_screen.dart`
  - `backend/tests/api/test_voice_tts.py`, `mobile/android/app/src/test/kotlin/ai/saarthi/voice/VoicePipelineTest.kt`, `mobile/test/chat_screen_test.dart`
- **Tests / Verification:**
  - Backend: `python -m ruff check .` (PASS), `python -m mypy app` (PASS, 54 files), `python -m pytest --tb=short -q` (81 passed; 11 new tests in `test_voice_tts.py`)
  - Flutter: `flutter --no-version-check analyze` (PASS), `flutter --no-version-check test` (12 passed; 2 new offline/Done widget tests)
  - Android: `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug --no-daemon` (26 unit tests passed, lint PASS)
- **Open issues:**
  - `mobile/lib/core/backend_api.dart` now includes `offlinePlanFor` helper (alongside prior formatting).

---

## Phase 4 — Safety hardening
- **Date:** 2026-11-29
- **Summary:**
  - Expanded backend safety denylists and veto rules (`_DENY_PACKAGES` for UPI/banking/wallet/Aadhaar/DigiLocker, `REMOTE_ACCESS_PACKAGES` for AnyDesk/TeamViewer/QuickSupport/RustDesk/AirDroid, `_HIGH_RISK_LABELS` for payment/delete-account/sign-out/factory-reset, `veto_step_reason`) in [backend/app/safety/policy.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/safety/policy.py) and wired plan-step veto checks into `safety_node` ([backend/app/agent/nodes/safety.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/agent/nodes/safety.py)).
  - Added `GET /v1/safety/config` ([backend/app/api/v1/safety.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/api/v1/safety.py)) serving denylists for local caching.
  - Implemented local-only `SafetyConfigCache`, `SensitiveScreenDetector` (`isPassword`, numeric password `InputType`, cached package denylist, EN/TA/HI keywords, and documented `FLAG_SECURE` Phase 0 finding), and `ScamGuard` (`TelephonyManager` call state + payment/remote-access app pause with "Continue"/"Stop") under `mobile/android/app/src/main/kotlin/ai/saarthi/safety/`.
  - Wired `SaarthiAccessibilityService` to immediately close the overlay (`stopGuidanceAndRestoreBubble`), speak the localized halt line, and send a `SENSITIVE` halt event with zero screen content (`BackendClient.sendSensitiveHalt`), plus fixed `BackendClient.snapshotToJson` to propagate `s.isSensitive`.
- **Files touched:**
  - `backend/app/safety/policy.py`, `backend/app/agent/nodes/safety.py`, `backend/app/api/v1/safety.py`, `backend/app/main.py`
  - `mobile/android/app/src/main/AndroidManifest.xml`, `mobile/android/app/src/main/kotlin/ai/saarthi/safety/{SafetyConfigCache.kt,SensitiveScreenDetector.kt,ScamGuard.kt}`
  - `mobile/android/app/src/main/kotlin/ai/saarthi/{screen/ScreenNormalizer.kt,net/BackendClient.kt,accessibility/SaarthiAccessibilityService.kt}`
  - `backend/tests/agent/test_safety_p4.py`, `mobile/android/app/src/test/kotlin/ai/saarthi/safety/SafetyHardeningTest.kt`, `docs/PROGRESS.md`
- **Tests / Verification:**
  - Backend: `python -m ruff check .` (PASS), `python -m mypy app` (PASS, 55 files), `python -m pytest --tb=short -q` (89 passed; 8 new tests in `test_safety_p4.py`)
  - Flutter: `flutter --no-version-check analyze` (PASS), `flutter --no-version-check test` (12 passed)
  - Android: `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug --no-daemon` (30 unit tests passed including 4 in `SafetyHardeningTest`, lint PASS)
- **Open issues:**
  - None blocking; Phase 5 wires `SessionStreamClient` plan-ahead execution and async verification.

---

## Phase 5 — Plan-ahead execution
- **Date:** 2026-11-29
- **Summary:**
  - Extended `StepSpec` (`target_selector`, `instructions_by_lang`, `tts_audio_url`, `expected_after_signature`) and `SessionStream` (`plan_ahead`) in [docs/schemas/StepSpec.json](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/docs/schemas/StepSpec.json), [docs/schemas/SessionStream.json](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/docs/schemas/SessionStream.json), and [scripts/gen_models.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/scripts/gen_models.py), and regenerated Pydantic v2 and Kotlin DTOs.
  - Added swappable `Planner` and `StepVerifier` interfaces in [backend/app/agent/interfaces.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/agent/interfaces.py).
  - Enriched Layer 1 KB plans in [backend/app/nav/planner.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/nav/planner.py) with `target_selector` fallback chains, localized instructions (`en`/`ta`/`hi`/`ta_mixed`), SHA-256 cached `tts_audio_url` links, and `expected_after_signature` fingerprints.
  - Wired asynchronous `verify_node` -> `recover_node` background checking on `/v1/sessions/{id}/stream` ([backend/app/api/v1/sessions.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/api/v1/sessions.py)) so on-script plan-ahead steps receive immediate `ack` without blocking, while off-script deviations emit recovery `step_directive`s (preserving ≤ 25 directives / ≤ 3 failures per step).
  - Implemented `PlanAheadExecutor` ([mobile/android/app/src/main/kotlin/ai/saarthi/resolve/PlanAheadExecutor.kt](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/mobile/android/app/src/main/kotlin/ai/saarthi/resolve/PlanAheadExecutor.kt)) resolving steps locally with `StepResolver` and advancing via `expectedAfterSignature` / `expectedPackage` while reporting in the background.
- **Files touched:**
  - `docs/schemas/{StepSpec.json,SessionStream.json}`, `scripts/gen_models.py`, `backend/app/agent/schemas.py`, `mobile/android/app/src/main/kotlin/ai/saarthi/net/model/Models.kt`
  - `backend/app/agent/{interfaces.py,state.py,nodes/plan.py}`, `backend/app/nav/planner.py`, `backend/app/api/v1/sessions.py`
  - `mobile/android/app/src/main/kotlin/ai/saarthi/resolve/PlanAheadExecutor.kt`
  - `backend/tests/api/{test_ws_stream.py,test_plan_ahead.py}`, `mobile/android/app/src/test/kotlin/ai/saarthi/resolve/PlanAheadExecutorTest.kt`, `docs/PROGRESS.md`
- **Tests / Verification:**
  - Backend: `python -m ruff check .` (PASS), `python -m mypy app` (PASS, 56 files), `python -m pytest --tb=short -q` (92 passed including 2s-delayed async server test & deviation recovery test)
  - Flutter: `flutter --no-version-check analyze` (PASS), `flutter --no-version-check test` (12 passed)
  - Android: `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug --no-daemon` (31 unit tests passed including `PlanAheadExecutorTest`, lint PASS)
- **Open issues:**
  - None blocking; Phase 6 adds the Layer 2 live screen agent (`live_agent_node`) for unknown tasks/apps.

---

## Phase 6 — Live screen agent (Layer 2)
- **Date:** 2026-11-29
- **Summary:**
  - Extended `Element` (`scrollable`, `clickable_ancestor_id`) and added `LiveAgentDecision` schema (`action`, `element_id`, `instruction`, `expected_change`, `step_estimate`, `confidence`) in [docs/schemas/Element.json](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/docs/schemas/Element.json), [docs/schemas/LiveAgentDecision.json](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/docs/schemas/LiveAgentDecision.json), and [scripts/gen_models.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/scripts/gen_models.py), regenerating Pydantic v2 and Kotlin DTOs.
  - Updated `GEMINI_MODEL` default from deprecated `gemini-3.5-flash-lite` to `gemini-3.8-flash` and added `LIVE_AGENT_KB_THRESHOLD`, `LIVE_AGENT_CONFIDENCE_THRESHOLD`, and `LIVE_AGENT_CACHE_TTL_SECONDS` in [backend/app/core/config.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/core/config.py), `.env.example`, `.env.prod.example`, and [docs/CONFIG.md](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/docs/CONFIG.md).
  - Updated Android perception (`RedactedSnapshot.kt`, `ScreenNormalizer.kt`, `ScreenDiffBuilder.kt`, `SaarthiAccessibilityService.kt`) so non-interactive visible labels are preserved with `clickable = false` and `scrollable` / `clickableAncestorId` propagate.
  - Implemented `live_agent_node` ([backend/app/agent/nodes/live_agent.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/agent/nodes/live_agent.py)) with strict element-ID validation (rejecting coordinates, resolving `clickable_ancestor_id`, retrying once on error, falling back to `AskDirective` on 2nd failure or low confidence), Phase 4 `veto_step_reason` enforcement, `lint_speech_text()` ≤ 15 words, and TTL `LiveAgentCache` keyed by `(package, app_version, screen_fingerprint, goal_embedding_bucket)`.
  - Wired Layer 1 → Layer 2 fallback in [backend/app/agent/nodes/plan.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/agent/nodes/plan.py) and [backend/app/agent/graph.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/agent/graph.py).
  - Added 10-app / 50-task recorded evaluation harness ([eval/live_agent/runner.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/eval/live_agent/runner.py), [eval/live_agent/fixtures/tasks_50.json](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/eval/live_agent/fixtures/tasks_50.json)).
- **Files touched:**
  - `docs/schemas/{Element.json,LiveAgentDecision.json}`, `scripts/gen_models.py`, `backend/app/agent/schemas.py`, `mobile/android/app/src/main/kotlin/ai/saarthi/net/model/Models.kt`
  - `backend/app/core/config.py`, `.env.example`, `.env.prod.example`, `docs/{CONFIG.md,PROGRESS.md}`
  - `backend/app/agent/{state.py,graph.py,nodes/plan.py,nodes/live_agent.py}`
  - `mobile/android/app/src/main/kotlin/ai/saarthi/{screen/RedactedSnapshot.kt,screen/ScreenNormalizer.kt,net/ScreenDiffBuilder.kt,accessibility/SaarthiAccessibilityService.kt}`
  - `eval/live_agent/{__init__.py,runner.py,fixtures/tasks_50.json}`
  - `backend/tests/agent/test_live_agent.py`, `mobile/android/app/src/test/kotlin/ai/saarthi/screen/ScreenPerceptionTest.kt`
- **Tests / Verification:**
  - Backend: `python -m ruff check .` (PASS), `python -m mypy app` (PASS, 57 files), `python -m pytest --tb=short -q` (98 passed, including 6 new Phase 6 tests & 50-task harness), `python -m eval.live_agent.runner` (50/50 tasks, 150/150 steps)
  - Flutter: `flutter --no-version-check analyze` (PASS), `flutter --no-version-check test` (12 passed)
  - Android: `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug --no-daemon` (PASS, including new `ScreenPerceptionTest` for non-clickable labels, `scrollable`, and `clickableAncestorId`)
- **Open issues:**
  - `SaarthiAccessibilityService.collectNodes` sets `clickable` and `scrollable` from `AccessibilityNodeInfo`, while `clickableAncestorId` population during tree walk can be further enriched if needed.

---

## Phase 7 — Grounded high-level plan & Plan & Confirm screen
- **Date:** 2026-11-29
- **Summary:**
  - Added Google-Search-grounded high-level planning (`fetch_grounded_high_level_plan`, `parse_grounded_steps`) using `google-genai` `Tool(google_search=GoogleSearch())` in [backend/app/agent/nodes/grounded_plan.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/agent/nodes/grounded_plan.py), returning 3–7 concise steps and debug-only `grounding_source_urls`.
  - Stored `high_level_plan` and `grounding_source_urls` in `SessionState` ([backend/app/agent/state.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/agent/state.py)) and wired `plan_node` ([backend/app/agent/nodes/plan.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/agent/nodes/plan.py)) to fetch grounded steps on Layer 1 KB miss before step 1, emitting `ConfirmIntentDirective` when no live snapshot is present yet.
  - Passed `high_level_plan` into `live_agent_node` ([backend/app/agent/nodes/live_agent.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/agent/nodes/live_agent.py)) with explicit prompt instructions that live screen `Elements` always override conflicting hints.
  - Extended `EventResponse` in [scripts/gen_models.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/scripts/gen_models.py) and `/v1/sessions/{id}/events` ([backend/app/api/v1/sessions.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/api/v1/sessions.py)) with `high_level_plan` (never exposing `grounding_source_urls`).
  - Updated Flutter `SaarthiBackendApi.parseEventResponse` ([mobile/lib/core/backend_api.dart](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/mobile/lib/core/backend_api.dart)) and `ChatScreen` ([mobile/lib/features/conversation/chat_screen.dart](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/mobile/lib/features/conversation/chat_screen.dart)) to render grounded Plan & Confirm cards with "Start Guidance" and "Cancel" actions.
- **Files touched:**
  - `scripts/gen_models.py`, `backend/app/agent/schemas.py`, `mobile/android/app/src/main/kotlin/ai/saarthi/net/model/Models.kt`
  - `backend/app/agent/{state.py,nodes/grounded_plan.py,nodes/plan.py,nodes/live_agent.py}`, `backend/app/api/v1/sessions.py`
  - `mobile/lib/core/backend_api.dart`, `mobile/lib/features/conversation/chat_screen.dart`
  - `backend/tests/agent/test_grounded_plan.py`, `mobile/test/chat_screen_test.dart`, `docs/PROGRESS.md`
- **Tests / Verification:**
  - Backend: `python -m ruff check .` (PASS), `python -m mypy app` (PASS, 58 files), `python -m pytest --tb=short -q` (101 passed; 3 new tests in `test_grounded_plan.py` covering step clamping, URL hiding, and live-screen override of conflicting hints)
  - Flutter: `flutter --no-version-check analyze` (PASS), `flutter --no-version-check test` (14 passed; 2 new tests for `high_level_plan` parsing and Plan & Confirm Cancel)
  - Android: `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug --no-daemon` (BUILD SUCCESSFUL)
- **Open issues:**
  - None blocking; Phase 8 adds app launch, not-installed handling, scroll/in-app search/disambiguation UI, OEM/SDK context, and overlay collision/tap-target guarantees.

---

## Phase 8 — App launch, not-installed, scroll, in-app search & disambiguation UX
- **Date:** 2026-11-29
- **Summary:**
  - Added `AppLaunchHelper` ([mobile/android/app/src/main/kotlin/ai/saarthi/resolve/AppLaunchHelper.kt](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/mobile/android/app/src/main/kotlin/ai/saarthi/resolve/AppLaunchHelper.kt)) with `PackageManager.getLaunchIntentForPackage` checks, localized `"Swipe up to see all apps, or tap Open it for me"` launcher guidance, and not-installed Play Store fallback (`market://details?id=<pkg>`).
  - Extended `LiveAgentDecision` schema (`options`, max 3) in [docs/schemas/LiveAgentDecision.json](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/docs/schemas/LiveAgentDecision.json) and [scripts/gen_models.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/scripts/gen_models.py), and wired `StepCardView.bindOptions` + `OverlayManager.showStep` to render 2–3 large `≥48dp` option buttons for `ask_user` disambiguation.
  - Added `android_sdk` to `SessionState` ([backend/app/agent/state.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/agent/state.py)) and included `(package, app_version, oem, android_sdk, fingerprint, goal_bucket)` in `LiveAgentCache` and `_build_live_prompt` ([backend/app/agent/nodes/live_agent.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/agent/nodes/live_agent.py)).
  - Extracted `OverlayManager.computeSpotlightBoxSize` (`≥48×48dp` minimum) and verified collision-flip (`CardPlacement.computeBannerPlacement`) and arrow clearance (`CardPlacement.chooseArrowSide`).
- **Files touched:**
  - `docs/schemas/LiveAgentDecision.json`, `scripts/gen_models.py`, `backend/app/agent/schemas.py`, `mobile/android/app/src/main/kotlin/ai/saarthi/net/model/Models.kt`
  - `backend/app/agent/{state.py,nodes/live_agent.py}`
  - `mobile/android/app/src/main/kotlin/ai/saarthi/{resolve/AppLaunchHelper.kt,overlay/StepCardView.kt,overlay/OverlayManager.kt}`
  - `backend/tests/agent/test_phase8_ux.py`, `mobile/android/app/src/test/kotlin/ai/saarthi/overlay/Phase8UxAndGeometryTest.kt`, `docs/PROGRESS.md`
- **Tests / Verification:**
  - Backend: `python -m ruff check .` (PASS), `python -m mypy app` (PASS, 58 files), `python -m pytest --tb=short -q` (103 passed; 2 new tests in `test_phase8_ux.py`)
  - Flutter: `flutter --no-version-check analyze` (PASS), `flutter --no-version-check test` (14 passed)
  - Android: `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug --no-daemon` (BUILD SUCCESSFUL, including `Phase8UxAndGeometryTest`)
- **Open issues:**
  - None blocking; Phase 9 adds fuzzy screen fingerprints keyed by app version and OEM.

---

## Phase 9 — Fuzzy screen fingerprints keyed by app version & OEM
- **Date:** 2026-11-29
- **Summary:**
  - Implemented structural fuzzy screen fingerprinting (`compute_fuzzy_fingerprint`, `jaccard_similarity`) over `(role, resource_id, class_name)` ignoring text in [backend/app/nav/fingerprint.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/nav/fingerprint.py) and [FuzzyScreenFingerprint.kt](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/mobile/android/app/src/main/kotlin/ai/saarthi/screen/FuzzyScreenFingerprint.kt).
  - Added configurable `FUZZY_FINGERPRINT_THRESHOLD=0.8` in [backend/app/core/config.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/core/config.py), `.env.example`, `.env.prod.example`, and [docs/CONFIG.md](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/docs/CONFIG.md).
  - Added `fuzzy_fingerprint` columns to `NavScreenRow` and `NavDestinationRow` ([backend/app/db/models.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/db/models.py)) with Alembic migration [0003_fuzzy_fingerprint.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/db/alembic/versions/0003_fuzzy_fingerprint.py).
  - Updated `AppNavGraph.match_screen` ([backend/app/nav/graph.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/nav/graph.py)) and `matches_expected_screen` in `verify_node` ([backend/app/agent/nodes/verify.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/agent/nodes/verify.py)) to match exact signatures first and fall back to fuzzy Jaccard `>= 0.8`, while `resolve_nav_app` prefers exact `(package, version_range, oem)` and falls back to `generic`/`*`.
- **Files touched:**
  - `backend/app/nav/{fingerprint.py,graph.py}`, `backend/app/agent/nodes/verify.py`, `backend/app/core/config.py`
  - `backend/app/db/{models.py,alembic/versions/0003_fuzzy_fingerprint.py}`
  - `.env.example`, `.env.prod.example`, `docs/{CONFIG.md,PROGRESS.md}`
  - `mobile/android/app/src/main/kotlin/ai/saarthi/screen/FuzzyScreenFingerprint.kt`
  - `backend/tests/nav/test_fuzzy_fingerprint.py`, `mobile/android/app/src/test/kotlin/ai/saarthi/screen/ScreenPerceptionTest.kt`
- **Tests / Verification:**
  - Backend: `python -m ruff check .` (PASS), `python -m mypy app` (PASS, 60 files), `python -m pytest --tb=short -q` (106 passed; 3 new tests in `test_fuzzy_fingerprint.py`)
  - Flutter: `flutter --no-version-check analyze` (PASS), `flutter --no-version-check test` (14 passed)
  - Android: `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug --no-daemon` (BUILD SUCCESSFUL, including `FuzzyScreenFingerprint` test)
- **Open issues:**
  - None blocking; Phase 10 adds opt-in trace logging, promotion to KB, stale-edge detection, and `docs/CRAWLING.md`.

---

## Phase 10 — Trace logging, KB promotion & stale-edge detection
- **Date:** 2026-11-29
- **Summary:**
  - Added opt-in `consent_trace` (default `false`) to `Preferences` ([docs/schemas/Preferences.json](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/docs/schemas/Preferences.json), [scripts/gen_models.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/scripts/gen_models.py), `Preference` table) and created `trace_logs` table ([backend/app/db/models.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/db/models.py), Alembic [0004_trace_logging.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/db/alembic/versions/0004_trace_logging.py)).
  - Implemented PII-gated `record_successful_trace`, `promote_ready_traces` (`N=3` identical paths -> candidate `NavScreenRow`s, `NavEdgeRow`s, and `NavDestinationRow(needs_review=True)`), `approve_candidate_destination`, and `record_edge_outcome` (`K=3` failures -> `status="stale"`) in [backend/app/nav/promote.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/nav/promote.py).
  - Added admin review endpoints `GET /v1/nav/candidates` and `POST /v1/nav/candidates/{dest_id}/approve` in [backend/app/api/v1/nav_admin.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/api/v1/nav_admin.py) and CLI [scripts/promote_traces.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/scripts/promote_traces.py).
  - Documented `ScreenCrawler` BFS device-farm execution and KB ingest workflow in [scripts/crawl_device_farm.ps1](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/scripts/crawl_device_farm.ps1) and [docs/CRAWLING.md](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/docs/CRAWLING.md).
- **Files touched:**
  - `docs/schemas/Preferences.json`, `scripts/gen_models.py`, `backend/app/agent/schemas.py`, `mobile/android/app/src/main/kotlin/ai/saarthi/net/model/Models.kt`
  - `backend/app/db/{models.py,alembic/versions/0004_trace_logging.py}`, `backend/app/nav/promote.py`, `backend/app/api/v1/nav_admin.py`, `backend/app/main.py`
  - `scripts/{promote_traces.py,crawl_device_farm.ps1}`, `docs/{CRAWLING.md,PROGRESS.md}`
  - `backend/tests/nav/test_trace_promotion.py`
- **Tests / Verification:**
  - Backend: `python -m ruff check .` (PASS), `python -m mypy app` (PASS, 63 files), `python -m pytest --tb=short -q` (107 passed; `test_trace_promotion.py` covering opt-in consent, PII gate, N=3 promotion, candidate approval, and K=3 stale-edge marking)
  - Flutter: `flutter --no-version-check analyze` (PASS), `flutter --no-version-check test` (14 passed)
  - Android: `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug --no-daemon` (BUILD SUCCESSFUL)
- **Open issues:**
  - None blocking; Phase 11 adds Layer 3 vision fallback with numbered marks and on-device blur.

---

## Phase 11 — Vision fallback with numbered marks & on-device blur (Layer 3)
- **Date:** 2026-11-29
- **Summary:**
  - Added configurable sparseness detector (`is_tree_sparse`, `VISION_MIN_LABELED_CLICKABLES=3`) in [backend/app/core/config.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/core/config.py), [backend/app/agent/nodes/vision_fallback.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/agent/nodes/vision_fallback.py), and [VisionFallbackHelper.kt](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/mobile/android/app/src/main/kotlin/ai/saarthi/screen/VisionFallbackHelper.kt).
  - Implemented `VisionFallbackHelper` on Android handling `ERROR_TAKE_SCREENSHOT_SECURE_WINDOW` as sensitive without retry, on-device content-region pixel-block blur (`pixelateRegion`), numbered clickable marks (`assignNumberedMarks`), and downscaling/JPEG compression (`blurAndAnnotateForUpload`).
  - Implemented `vision_fallback_node` ([backend/app/agent/nodes/vision_fallback.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/agent/nodes/vision_fallback.py)) gated by opt-in `prefs.visual_fallback` (default `false`), mapping Gemini `mark_number` to grounded `element_id` via `validate_live_decision`, and discarding screenshot bytes immediately without trace persistence.
- **Files touched:**
  - `backend/app/core/config.py`, `.env.example`, `.env.prod.example`, `docs/{CONFIG.md,PROGRESS.md}`
  - `backend/app/agent/nodes/vision_fallback.py`, `mobile/android/app/src/main/kotlin/ai/saarthi/screen/VisionFallbackHelper.kt`
  - `backend/tests/agent/test_vision_fallback.py`, `mobile/android/app/src/test/kotlin/ai/saarthi/screen/VisionFallbackTest.kt`
- **Tests / Verification:**
  - Backend: `python -m ruff check .` (PASS), `python -m mypy app` (PASS, 64 files), `python -m pytest --tb=short -q` (109 passed; 2 new tests in `test_vision_fallback.py`)
  - Flutter: `flutter --no-version-check analyze` (PASS), `flutter --no-version-check test` (14 passed)
  - Android: `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug --no-daemon` (BUILD SUCCESSFUL, including `VisionFallbackTest`)
- **Open issues:**
  - None blocking; Phase 12 adds code-mixed normalization and unified `eval/REPORT.md`.

---

## Phase 12 — Code-mixed normalization & unified eval report
- **Date:** 2026-11-29
- **Summary:**
  - Added swappable `TranscriptNormalizer` protocol and `RuleBasedTranscriptNormalizer` in [backend/app/agent/normalizer.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/agent/normalizer.py) converting Tanglish/Hinglish code-mixed utterances into English gloss and native Tamil/Hindi script variants.
  - Updated `search_destinations` ([backend/app/nav/search.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/nav/search.py)) to query all normalized forms and take the max similarity score across variants, and added code-mixed Tanglish/Hinglish examples + normalized gloss into `intent_node` ([backend/app/agent/nodes/intent.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/agent/nodes/intent.py)).
  - Created 150-utterance evaluation harness ([eval/utterances/utterances_150.json](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/eval/utterances/utterances_150.json), [eval/utterances/runner.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/eval/utterances/runner.py): 50 EN, 50 TA/ta_mixed, 50 HI/hi_mixed) and unified [eval/report.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/eval/report.py) writing [eval/REPORT.md](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/eval/REPORT.md).
- **Files touched:**
  - `backend/app/agent/{normalizer.py,nodes/intent.py}`, `backend/app/nav/search.py`
  - `eval/utterances/{__init__.py,runner.py,utterances_150.json}`, `eval/{report.py,REPORT.md}`
  - `backend/tests/agent/test_normalizer.py`, `docs/PROGRESS.md`
- **Tests / Verification:**
  - Backend: `python -m ruff check .` (PASS), `python -m mypy app` (PASS, 65 files), `python -m pytest --tb=short -q` (112 passed; 3 new tests in `test_normalizer.py`)
  - Eval: `python -m eval.report` -> `agent=100.0%, utt=100.0% (150/150), live=100.0% (50/50)` written to `eval/REPORT.md`
  - Flutter / Android: unchanged from Phase 11 (14 passed / BUILD SUCCESSFUL)
- **Open issues:**
  - None blocking; Phase 13 completes consent flow, `docs/PRIVACY.md`, `docs/PLAY_POLICY.md`, per-device deletion, and final E2E verification.

---

## Phase 13 — Consent flow, privacy docs, Play policy readiness & final E2E
- **Date:** 2026-11-29
- **Summary:**
  - Reviewed `saarthi_accessibility.xml` and documented Google Play `isAccessibilityTool` policy analysis plus Android 13+ sideloading "Restricted settings" onboarding steps in [docs/PLAY_POLICY.md](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/docs/PLAY_POLICY.md).
  - Documented the on-device vs. Mumbai `asia-south1` cloud data-flow map, retention, per-device deletion, and DPDP Act 2023 legal-review flags in [docs/PRIVACY.md](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/docs/PRIVACY.md).
  - Implemented EN/TA/HI plain-language large-text read-aloud `ConsentScreen` ([mobile/lib/features/onboarding/consent_screen.dart](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/mobile/lib/features/onboarding/consent_screen.dart)) with optional trace logging and vision fallback switches defaulting to OFF, plus `SaarthiBridge.speak` ([mobile/lib/core/saarthi_bridge.dart](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/mobile/lib/core/saarthi_bridge.dart)).
  - Extended per-device deletion (`DELETE /v1/devices/me` and `DELETE /v1/devices/me/data`) in [backend/app/api/v1/devices.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/api/v1/devices.py) to also purge `TraceLogRow` entries.
  - Added final fake-phone E2E test ([backend/tests/agent/test_final_e2e.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/tests/agent/test_final_e2e.py)) covering Layer 1, Layer 2, Layer 3, sensitive-screen halt, high-risk/scam veto, and per-device data deletion.
- **Files touched:**
  - `docs/{PLAY_POLICY.md,PRIVACY.md,PROGRESS.md}`
  - `backend/app/api/v1/devices.py`, `backend/tests/agent/test_final_e2e.py`
  - `mobile/lib/core/saarthi_bridge.dart`, `mobile/lib/features/onboarding/consent_screen.dart`, `mobile/test/consent_screen_test.dart`
- **Tests / Verification:**
  - Backend: `python scripts/check_secrets.py` (OK), `python -m ruff check .` (PASS), `python -m mypy app` (PASS, 65 files), `python -m pytest --tb=short -q` (113 passed, including `test_final_e2e.py`)
  - Eval: `python -m eval.report` -> `agent=100.0%, utt=100.0% (150/150), live=100.0% (50/50)` in `eval/REPORT.md`
  - Flutter: `flutter --no-version-check analyze` (PASS), `flutter --no-version-check test` (15 passed, including `consent_screen_test.dart`)
  - Android: `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug --no-daemon` (BUILD SUCCESSFUL)
- **Open issues:**
  - Legal counsel sign-off on DPDP Act 2023 items flagged in `docs/PRIVACY.md` and Play Console `isAccessibilityTool` declaration in `docs/PLAY_POLICY.md` prior to public store release.

---

## Post-Audit Runtime Wiring & Hardening (Phases 0–13)
- **Date:** 2026-11-29
- **Summary:**
  - Wired `OnboardingScreen` → `ConsentScreen` → `/home` with `SaarthiBackendApi.updateConsentPreferences` ([onboarding_screen.dart](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/mobile/lib/features/onboarding/onboarding_screen.dart), [backend_api.dart](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/mobile/lib/core/backend_api.dart)), added `"speak"` (`TtsSpeaker`) and `"inspectApp"` (`AppLaunchHelper`) handlers to [SaarthiHostApiImpl.kt](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/mobile/android/app/src/main/kotlin/ai/saarthi/bridge/SaarthiHostApiImpl.kt), and persisted `consent_trace` in [preferences.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/api/v1/preferences.py) and [sessions.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/api/v1/sessions.py).
  - Wired `SessionStreamClient`, `PlanAheadExecutor`, `VisionFallbackHelper` (`takeScreenshot` + `ERROR_TAKE_SCREENSHOT_SECURE_WINDOW` local halt), and live `clickableAncestorId` tracking into [SaarthiAccessibilityService.kt](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/mobile/android/app/src/main/kotlin/ai/saarthi/accessibility/SaarthiAccessibilityService.kt).
  - Connected `vision_fallback_node` routing into [graph.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/agent/graph.py), `record_successful_trace` into [sessions.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/api/v1/sessions.py), EN/TA/HI labelling & embedding via `labeller.py` into `approve_candidate_destination` ([promote.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/nav/promote.py)), `fuzzy_fingerprint` generation into [importer.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/nav/importer.py), and `match_screen` into `find_path` ([graph.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/nav/graph.py)).
  - Migrated [gemini.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/app/integrations/gemini.py) and [test_intent.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/tests/agent/test_intent.py) off deprecated `google.generativeai` onto `google.genai`, eliminating all deprecation warnings.
  - Enriched [eval/report.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/eval/report.py) / [eval/REPORT.md](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/eval/REPORT.md) with per-language, per-app (10 apps), and per-manufacturer breakdowns, and expanded [test_final_e2e.py](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/tests/agent/test_final_e2e.py) + [consent_screen_test.dart](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/mobile/test/consent_screen_test.dart).
- **Tests / Verification:**
  - `python scripts/check_secrets.py` (OK), `python -m eval.report` (`agent=100.0%, utt=100.0%, live=100.0%`)
  - Backend: `python -m ruff check .` (PASS), `python -m mypy app` (PASS, 65 files), `python -m pytest --tb=short -q` (113 passed, 0 warnings)
  - Flutter: `flutter --no-version-check analyze` (PASS), `flutter --no-version-check test` (16 passed)
  - Android: `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug --no-daemon` (BUILD SUCCESSFUL)
- **Open issues:**
  - Remaining pre-production checks: real physical device usability sessions, live audio Wispr accuracy under background noise, and legal counsel DPDP/Play Console sign-off.














