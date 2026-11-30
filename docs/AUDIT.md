# Saarthi AI — Phase 0 Codebase Audit

**Date:** 2026-11-29  
**Branch:** `feat/saarthi-v2` (branched from `main` at `d67e16b`)  
**Scope:** Full comparison of the repository against the v2 cloud-first three-layer architecture before Phase 1 changes.

---

## 1. Executive Summary

Saarthi currently has a working **backend FastAPI + LangGraph + Navigation KB** foundation, a **Flutter UI shell** (onboarding, home, chat, preferences, history), a **native Android Guided Mode overlay** (`SaarthiAccessibilityService` + `OverlayManager`), and a **debug-only BFS screen crawler** (`ScreenCrawler`). However, several critical links between layers are stubbed, disconnected, or rely on hardcoded local fallbacks:

1. **Voice input is disconnected end-to-end:** `VoiceController.kt`, `WisprStreamer.kt`, `Vad.kt`, `Packetizer.kt`, `ControlGrammar.kt`, `FallbackRecognizer.kt`, and `TokenStore.kt` exist as isolated unit-tested classes, but are never wired into `MainActivity.kt`, `SaarthiHostApiImpl.kt`, `FloatingOverlayService.kt`, or Flutter UI (`HomeScreen` / `ChatScreen`).
2. **Backend transport is REST-only and partial:** Flutter sends `UTTERANCE` via HTTP `POST /v1/sessions/{id}/events`, while `SaarthiAccessibilityService` only calls `POST /v1/sessions/{id}/recover` after 3 seconds of missing target. There is no WebSocket session stream, no Redis state store, no step-by-step live agent, and no vision fallback.
3. **Embeddings use deprecated `models/text-embedding-004` via deprecated `google-generativeai` SDK:** Not configurable, no model/version columns on `nav_destinations`, and `alembic` is listed in `pyproject.toml` without an `alembic/` migration environment.
4. **Safety & compliance gaps:** No `FLAG_SECURE` detection exists in code (and `AccessibilityService` cannot inspect other windows' `FLAG_SECURE`), `BackendClient.snapshotToJson` hardcodes `"sensitive": false`, `ScreenNormalizer` omits `checked` from `RedactedElement`, no `TelephonyManager` scam guard exists, and onboarding consent does not persist to the backend `consents` table.

---

## 2. Layer-by-Layer Audit (Exists vs. Stubbed vs. Differs)

### 2.1 Flutter App (`mobile/lib/`)

| Component | What Exists | What Is Stubbed / Differs |
|---|---|---|
| `main.dart`, `core/app_theme.dart`, `core/app_language.dart` | Material 3 warm theme; single-language switching (`en`, `ta`, `hi`) persisted locally via `SharedPreferences`; auto-shows floating bubble on `AppLifecycleState.paused`. | `AppLanguage` only supports `en`, `ta`, `hi` (backend `Preferences` defaults to `ta_mixed`). |
| `features/onboarding/onboarding_screen.dart` | 6-step flow (Disclosure, Accessibility, Overlay, Microphone, Notifications, Ready) with EN/TA/HI text. | **"Not now" is a no-op (`onPressed: () {}`).** Consent is never sent to backend `consents` table (and no `/v1/consents` endpoint exists). No Android 13+ restricted-settings walkthrough, no battery-optimization step in `_steps`, and `isTamilTtsAvailable()` is never called. |
| `features/home/home_screen.dart` | "Ask Saarthi", "Message Chat", language chips, 3 quick-action tiles, and accessibility-disabled re-enable card (`C1`). | Tapping "Ask Saarthi" only opens `ChatScreen(startListening: true)`, which does not start mic capture. |
| `features/conversation/chat_screen.dart` | Typed chat, quick prompts, plan card with numbered steps, and "Start Guidance" button calling `SaarthiBridge.startGuidance`. | Voice listening banner (`_listening`) is purely visual ("Listening… or type below") with no audio recording or Wispr STT integration. |
| `features/preferences/preferences_screen.dart` | UI controls for language, speech rate, caption script, echo, visual fallback, share contact names. | **In-memory widget state only** — changes are never persisted to `SharedPreferences` or synced to `GET/PUT /v1/preferences`. |
| `features/history/history_screen.dart` | Renders passed `List<TaskOutcomeItem>` (empty state says transcripts are never saved). | `HomeScreen` instantiates `HistoryScreen()` with default empty list; no persistence or backend sync. |
| `core/backend_api.dart` | Auto-registers device & creates session against `http://10.0.2.2:8000` or `http://localhost:8000`; sends `UTTERANCE` to `/v1/sessions/{id}/events`; parses `plan` into `GuidanceStepItem`s; falls back to hardcoded offline plans on exception. | REST-only; does not stream screen changes or taps; only handles `UTTERANCE`; hardcoded local dev URLs; waits up to 2–4s connection timeout before offline fallback when offline. |
| `core/saarthi_bridge.dart` & `pigeons/saarthi.dart` | `pigeons/saarthi.dart` defines `SaarthiHostApi` & `SaarthiFlutterApi`; `SaarthiBridge` manually wraps `MethodChannel('ai.saarthi/host')`. | **Pigeon codegen was never run or wired.** `SaarthiBridge` ignores Pigeon entirely and exposes only guidance/bubble/permission settings methods (no `startSession`, `openMic`, `closeMic`, `getPreferences`, `isTamilTtsAvailable`, or `SaarthiFlutterApi` event stream). |

### 2.2 Android Native Core (`mobile/android/app/src/main/kotlin/ai/saarthi/`)

| Component | What Exists | What Is Stubbed / Differs |
|---|---|---|
| `accessibility/SaarthiAccessibilityService.kt` | Dormant unless `sessionActive`; scans topmost app/popup windows (`activeAppRoots`); detects `TYPE_VIEW_CLICKED`, window/content/scroll events; handles local plan execution (`findBoundsForStep`, skip-ahead, `TYPE_VIEW_CLICKED` matching, 3s missing-target recovery via `BackendClient.recoverMissingTarget`, 15s idle pulse escalation, 4s completion auto-dismiss). | Missing `AccessibilityNodeInfo` `checked` extraction; missing `TelephonyManager` scam guard; missing `takeScreenshot()` vision fallback; does not send `SCREEN_CHANGED` / `tap_observed` events to backend during normal guidance; hardcoded 4-app package denylist; `EventDebouncer` initialized at 150ms vs 300ms/400ms in doc comments. |
| `overlay/OverlayManager.kt`, `StepCardView.kt`, `CardPlacement.kt`, `MicBubbleView.kt`, `FloatingOverlayService.kt` | Strictly 2 overlay windows in Guided Mode (`HighlightCanvasView` with `FLAG_NOT_TOUCHABLE` + `LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS`, `StepCardView` with top/bottom flip placement + Repeat/Back/Stop + TalkBack announcements) and `MicBubbleView` outside Guided Mode. | Highlight color is `#FFB300` / `#FFD54F` rather than `#D49B28`; `MicBubbleView` is `60dp` rather than `64dp`; `StepCardView` uses Android Views (not Jetpack Compose) and lacks a Talk button; `FloatingOverlayService` runs `foregroundServiceType="specialUse"` (no mic FGS wiring). |
| `screen/Redactor.kt`, `ScreenNormalizer.kt`, `ScreenSignature.kt`, `RedactedSnapshot.kt` | Regex redaction for UPI, email, card, IFSC, Aadhaar, phone + OTP context detection; 60-element cap & 80-char truncation; fail-closed `try/catch -> null`; dynamic-text-immune `ScreenSignature` (SHA-256 first 8 bytes). | **Baseline bug found & fixed in Phase 0:** `Redactor.UPI_REGEX` lacked negative lookahead so `user@example.com` became `[upi].com`. `ScreenNormalizer` ignores `RawNode.checked` when creating `RedactedElement` (does not store `checked`), and `Redactor` lacks WhatsApp chat-row `[contact]`/`[message]` redaction in `Redactor.kt` (handled only in debug `CrawlerTreeTools.kt`). |
| `resolve/StepResolver.kt`, `PostconditionEvaluator.kt` | Weighted matcher (0.45 exact, 0.35 fuzzy/contains, 0.25 viewId, 0.10 role, 0.10 region, 0.10 clickable; threshold 0.55 with 0.15 tie gap); evaluates 4 postcondition variants. | **Divergence:** `StepResolver` threshold is `0.55` vs `0.60` in `01-architecture.md`. `PostconditionEvaluator` ignores `checked` in `ElementState`. Neither `PostconditionEvaluator` nor `StepResolver` drives `SaarthiAccessibilityService` postcondition verification (service only checks `expectedPackage` or next-step skip-ahead). |
| `voice/*` (`VoiceController.kt`, `WisprStreamer.kt`, `Vad.kt`, `Packetizer.kt`, `ControlGrammar.kt`, `FallbackRecognizer.kt`, `TtsSpeaker.kt`) | `TtsSpeaker` works for local Android TTS (`ta-IN`/`hi-IN`/`en-IN`, rate 0.85, ducking, chunking). Other voice classes implement capture, VAD, 1s packetizer, Wispr WS protocol, control grammar, and L1–L4 circuit breaker in isolation. | **Not wired anywhere in app lifecycle.** `VoiceController` and `WisprStreamer` are never instantiated by `MainActivity`, `FloatingOverlayService`, or `SaarthiAccessibilityService`. `WisprStreamer.kt` sends single `audio` string per `append` message and never uses `onRefreshToken`; no 800ms silence auto-commit or "Done" UI; no cloud neural TTS cache; no connectivity check / pre-recorded offline clip; `FallbackRecognizer` is just a state machine without Android `SpeechRecognizer` or Wispr REST implementation. |
| `net/BackendClient.kt`, `TokenStore.kt`, `model/Models.kt` | Typed OkHttp client accepting `RedactedSnapshot`; `Models.kt` generated from `scripts/gen_models.py`. | **Safety issue:** `BackendClient.snapshotToJson()` hardcodes `put("sensitive", false)` instead of `s.isSensitive` (and does not reject `s.isSensitive == true` defensively). `BackendClient.sendEvent()` is dead/unused code. `TokenStore.hasValidToken()` checks `lifetime > 0` instead of `< 20%` remaining (80% refresh rule). |
| `session/SessionCoordinator.kt` | Implements 13-state enum + valid transitions + `acceptDirective` (`eventSeq`, `snapshotId`, `OPEN_APP` + `localYesConfirmed`). | `MainActivity.kt` creates its own unused `SessionCoordinator` separate from `SaarthiAccessibilityService`'s internal `SessionCoordinator`. |

### 2.3 Debug Crawler (`mobile/android/app/src/debug/kotlin/ai/saarthi/crawl/`)

- Well-isolated inside `src/debug/` (enforced by unit test `releaseBuildSources_never_reference_or_include_crawler_classes`).
- `ScreenCrawler.kt` writes JSONL traces to `filesDir/crawl_traces/`, using `CrawlBlocklist` (EN/TA/HI action blocklist + terminal widget skip) and `CrawlerTreeTools` (collapses repeated content lists to structural row 0).
- Not yet integrated with device-farm scripts or live-trace promotion.

### 2.4 Backend (`backend/app/`)

| Component | What Exists | What Is Stubbed / Differs |
|---|---|---|
| `api/v1/*` (`devices`, `voice`, `sessions`, `preferences`, `health`) | Full REST endpoints for device registration/deletion, Wispr token minting (60/day, 1200s/day), session create/end/events/recover, preferences GET/PUT, health check. | **No WebSocket stream** (`/v1/sessions/{id}/stream`). **No `/v1/consents` endpoint** despite `consents` table in DB. **No cloud TTS endpoint/cache.** **No admin review queue** for KB candidates. `sessions.py` skips LangGraph completely if `gemini_api_key == "ci-placeholder"` and returns `_canned_response`. |
| `agent/` (`graph.py`, `state.py`, `nodes/*`, `schemas.py`, `prompts/*`) | LangGraph graph (`intent -> plan -> confirm -> safety -> respond` and `verify -> recover/resolve -> safety -> respond`); `safety_node` vetoes high-risk labels/packages, payment/OTP screens, and refused intents; `respond_node` lints speech <=15 words; `verify_node` checks 4 postconditions; `recover_node` handles loop guards (25 directives, 3 step failures, 1 replan). | **No live screen agent (`live_agent_node`)** for arbitrary unknown apps (current `resolve_node` only works step-by-step against a pre-built `Plan`, has no element-ID validation retry loop, no structured-action contract, no response cache, and no Google Search grounding). **No vision fallback node.** **No transliteration/code-mixed normalizer.** |
| `nav/` (`graph.py`, `search.py`, `planner.py`, `ingest.py`, `importer.py`, `labeller.py`) | SQLAlchemy models & SQL migrations (`0001_initial.sql`, `0002_nav_kb.sql`) with pgvector `VECTOR(768)` + SQLite `EmbeddingVector` fallback; recipe importer; crawl JSONL ingestor with PII guard; Gemini labeller; Dijkstra shortest-path planner integrated into `plan_node`. | **No Alembic setup** (`alembic.ini` / `alembic/` absent despite dependency). Exact SHA-256 `ScreenSignature` matching only (no fuzzy/MinHash fingerprints). No trace logging or candidate promotion loop from live runs. `labeller.py` and `search.py` rely on `text-embedding-004` with no `embedding_model` column. |
| `integrations/` (`gemini.py`, `wispr.py`) | `gemini.py` uses deprecated `google-generativeai` (`FutureWarning` emitted during tests) with default `gemini-3.5-flash-lite`; `wispr.py` calls `/v1/token/generate` & `/v1/token/revoke`. | `google-generativeai` is deprecated in favor of `google-genai`. No `SpeechRecognizer`, `Embedder`, `Planner`, `StepVerifier`, or `TtsProvider` abstraction interfaces. |
| `db/` & State | SQLAlchemy 2.0 async + `langgraph_checkpoints` SQL table; `installs`, `preferences`, `consents`, `sessions`, `task_runs`, `step_events`, `usage_voice`, `nav_*`. | **No Redis** for ephemeral `SessionState` with TTL; checkpoints live in Postgres/SQLite. |
| Observability / Deployment | `structlog` JSON logging (`test_log_lint.py` enforces G4); basic `backend/Dockerfile` and `docker-compose.yml`. | **No OpenTelemetry tracing.** No India-region (`asia-south1`) deployment manifests/docs (`docs/DEPLOY.md`). |

### 2.5 Schemas & Codegen (`docs/schemas/`, `scripts/gen_models.py`)

- `docs/schemas/*.json` defines 16 JSON Schemas.
- `scripts/gen_models.py` generates `backend/app/agent/schemas.py` and `mobile/android/app/src/main/kotlin/ai/saarthi/net/model/Models.kt`, **Wait:** `gen_models.py` currently emits hardcoded string templates (`PY_CONTENT`, `KT_CONTENT`) rather than dynamically parsing `docs/schemas/*.json`. (Still, both generated files match the schemas and pass `test_schemas.py`.)

---

## 3. Verification of Specific Phase 0 Audit Claims

### Claim 1: Which embedding model `nav/search.py` and `nav/labeller.py` call
- Both `backend/app/nav/search.py` (line 181) and `backend/app/nav/labeller.py` (line 401), as well as `backend/app/nav/importer.py` (line 568), call `app.integrations.gemini.embed_text(...)`.
- In `backend/app/integrations/gemini.py` line 98, `embed_text` **hardcodes `model="models/text-embedding-004"`** via `google.generativeai.embed_content`.
- There is no `EMBEDDING_MODEL` or `EMBEDDING_DIM` config field, and `nav_destinations` has no `embedding_model` or `embedding_version` columns.

### Claim 2: How sensitive screens are detected & whether `FLAG_SECURE` can ever fire
- **How sensitive screens are detected today:**
  1. **Local Android (`SaarthiAccessibilityService.kt` lines 565–610 & `ScreenNormalizer.kt` lines 15–62):**
     - Package denylist of 4 UPI packages (`com.google.android.apps.nbu.paisa.user`, `com.phonepe.app`, `net.one97.paytm`, `in.org.npci.upiapp`). *(Note: `policy.py` and `CrawlBlocklist.kt` also block `com.amazon.mShop.android.shopping`, which the live service misses.)*
     - `AccessibilityNodeInfo.isPassword` (`rawNodes.any { it.isPassword } || offscreenRawNodes.any { it.isPassword }`).
     - `Redactor.isSensitiveOtpContext(text)`: matches `"otp"`, `"one time"`, `"verify"`, `"code"`, `"passcode"` alongside any digit.
  2. **Backend (`safety/policy.py` & `agent/nodes/safety.py`):**
     - Package denylist (5 packages), `snapshot.sensitive == True`, payment keywords (`₹` / `rs.` / `upi pin` + `pay` / `confirm` / `send money`), OTP + digit screen text, high-risk target labels (`delete chat`, `pay`, etc.), and refused intents.
- **Can `FLAG_SECURE` ever fire today?**
  - **No.** Searching the entire codebase shows `FLAG_SECURE` appears only in documentation (`saarthi-docs/`, `implementation.md`, `eval/p1_checklist.md`), **not anywhere in Kotlin/Java code**.
  - Furthermore, on Android, an `AccessibilityService` **cannot read another app window's `WindowManager.LayoutParams.FLAG_SECURE` flag** via `AccessibilityWindowInfo` or `AccessibilityNodeInfo`. The only indirect way an accessibility service can detect a secure window is when `AccessibilityService.takeScreenshot()` (Android 11+ / API 30+) fails with `ERROR_TAKE_SCREENSHOT_SECURE_WINDOW` — which is not implemented yet and is only suitable for on-demand screenshot capture (Phase 11), not passive tree inspection.

### Claim 3: Whether offline plans in `backend_api.dart` are reachable when there is no network
- **Partially yes (for tap/typed paths), No (for voice):**
  - `SaarthiBackendApi.sendUtterance(message, lang)` (`mobile/lib/core/backend_api.dart` lines 74–164) attempts `_ensureSession` (`10.0.2.2:8000` and `localhost:8000`, 2s timeout each) and `POST /v1/sessions/{id}/events` (5s timeout). Any network exception is caught on line 160 and returns `_fallbackPlan(message, lang)`.
  - Therefore, when offline, **tapping `HomeScreen` quick tiles** (`WhatsApp help`, `Phone settings`) or **tapping quick-prompt chips / typing in `ChatScreen`** DOES reach the bundled offline plans (WhatsApp font size, notifications, wallpaper; Settings Wi-Fi, display font size) after ~4s of connection timeouts.
  - **However, voice input has no live path at all** (neither online Wispr nor offline `SpeechRecognizer`): `Ask Saarthi` merely opens `ChatScreen` with a static `"Listening… or type below"` banner. There is also no `ConnectivityManager` check, no pre-recorded offline voice prompt, and no dedicated offline card layout.

### Claim 4: How the phone talks to the backend today (REST per event vs persistent connection)
- **100% REST HTTP per call — no persistent backend connection exists:**
  - **Flutter (`mobile/lib/core/backend_api.dart`):** `http.post` / `http.put` to `/v1/devices/register`, `/v1/sessions`, `/v1/preferences`, and `/v1/sessions/{id}/events` (`UTTERANCE` only).
  - **Android native (`mobile/android/app/src/main/kotlin/ai/saarthi/net/BackendClient.kt`):** synchronous `OkHttpClient` calls (`Dispatchers.IO`) to `/v1/devices/register`, `/v1/sessions`, `/v1/sessions/{id}/events`, `/v1/sessions/{id}/recover`, and `/v1/sessions/{id}/end`.
  - During Guided Mode, `SaarthiAccessibilityService` only calls `recoverMissingTarget` (`POST /v1/sessions/{id}/recover`) on 3s target miss; `BackendClient.sendEvent` is unused.
  - The only WebSocket client in the repo is `WisprStreamer.kt`, which connects directly to Wispr Flow (`wss://platform-api.wisprflow.ai/...`), not to Saarthi's backend.

---

## 4. Baseline Checks & Trivial Phase 0 Fixes

### Trivial Fixes Applied in Phase 0
1. `mobile/android/app/src/main/kotlin/ai/saarthi/screen/Redactor.kt`: Fixed `UPI_REGEX` with negative lookahead `(?![a-zA-Z0-9]|\.[a-zA-Z])` so email addresses such as `user@example.com` are not partially masked as `[upi].com` before `EMAIL_REGEX` runs (which caused `ScreenPerceptionTest.redactor_masks_pii_and_preserves_times_dates_prices_versions` to fail).
2. `mobile/android/gradle.properties`: Added `android.jetifier.ignorelist=bcprov-jdk18on` so AGP's legacy Jetifier does not crash with `Unsupported class file major version 69` when running `:app:lintDebug` on `:shared_preferences_android:generateDebugUnitTestLintModel`.
3. `mobile/android/app/src/main/kotlin/ai/saarthi/voice/VoiceController.kt`: Added `@SuppressLint("MissingPermission")` on `startListening` (protected by runtime permission gate) and caught `SecurityException` around `AudioRecord` construction to satisfy Android Lint `MissingPermission`.
4. `mobile/android/app/build.gradle.kts`: Disabled `PropertyEscape` lint rule so Flutter-generated Windows backslashes in `local.properties` do not fail `:app:lintDebug`.

### Test & Lint Results (after Phase 0 fixes)

| Suite / Tool | Command | Result | Notes |
|---|---|---|---|
| Backend Lint | `python -m ruff check .` | **PASS** | 0 errors |
| Backend Type Check | `python -m mypy app` | **PASS** | 46 source files clean |
| Backend Tests | `python -m pytest --tb=short -q` | **PASS** | 59 passed (1 `FutureWarning` for deprecated `google.generativeai`) |
| Secrets Scan | `python scripts/check_secrets.py` | **PASS** | 0 secret patterns detected |
| Offline Eval Report | `python eval/report.py` | **PASS** | 70/70 cases (100.0%) |
| Flutter Analyze | `flutter --no-version-check analyze` | **PASS** | 0 issues |
| Flutter Tests | `flutter --no-version-check test` | **PASS** | 10 passed |
| Android Unit Tests | `.\gradlew.bat :app:testDebugUnitTest --no-daemon` | **PASS** | 20 passed (4 test classes) |
| Android Lint | `.\gradlew.bat :app:lintDebug --no-daemon` | **PASS** | 0 errors after `VoiceController` & `PropertyEscape` fixes |
