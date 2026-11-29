# Saarthi AI — Prioritised Build Prompts (`NEXT_PROMPTS.md`)

Each prompt below is scoped to **< ~400 lines of change**, ordered from smallest high-risk/high-value fixes to larger integration tasks, and tagged with external requirements (`[NO_DEVICE]`, `[NEEDS_DEVICE]`, `[NEEDS_API_KEY]`).

---

## Batch 1 — Pure Code Fixes (`[NO_DEVICE]`, no external keys)

### `P-01`: Fix Accessibility Flags & Remove Unused Play-Review Risk Flags `[NO_DEVICE]`
- **Why now:** `saarthi_accessibility.xml` omits `flagIncludeNotImportantViews` (causing empty/sparse trees on Compose/WhatsApp views) while declaring unused `canTakeScreenshot="true"` and `flagRequestEnhancedWebAccessibility` (Play Store rejection risk).
- **Files to touch:**
  - `mobile/android/app/src/main/res/xml/saarthi_accessibility.xml`
  - `mobile/android/app/src/main/kotlin/ai/saarthi/accessibility/SaarthiAccessibilityService.kt`
- **Acceptance criteria:**
  - `flagIncludeNotImportantViews` is present in both XML and `onServiceConnected()`.
  - `canTakeScreenshot` and `flagRequestEnhancedWebAccessibility` are removed.
- **Tests to add:** Unit/XML check in `ScreenPerceptionTest.kt` verifying `AccessibilityServiceInfo` flags.
- **Commands to verify:** `cd mobile/android && ./gradlew testDebugUnitTest`
- **Dependencies:** None.
- **Out of scope:** Physical device testing of WhatsApp tree dumps.

### `P-02`: Prioritize `ScreenNormalizer` Elements Before 60-Element Cap & Fix `StepResolver` Short-Label Matching `[NO_DEVICE]`
- **Why now:** `ScreenNormalizer` currently uses `take(60)` in raw tree order, dropping targets on long screens, and `StepResolver` uses raw `.contains(l)`, causing `"on"`/`"ok"`/`"pay"` false matches.
- **Files to touch:**
  - `mobile/android/app/src/main/kotlin/ai/saarthi/screen/ScreenNormalizer.kt`
  - `mobile/android/app/src/main/kotlin/ai/saarthi/resolve/StepResolver.kt`
  - `mobile/android/app/src/test/kotlin/ai/saarthi/screen/ScreenPerceptionTest.kt`
  - `mobile/android/app/src/test/kotlin/ai/saarthi/resolve/GuidanceAndOverlayTest.kt`
- **Acceptance criteria:**
  - `ScreenNormalizer` scores/sorts visible nodes (clickable + non-empty text/desc + viewId prioritized) before `.take(MAX_ELEMENTS)`.
  - `StepResolver` uses word-boundary matching (`\b...\b`) for labels ≤ 4 chars or single words instead of raw `c.contains(l)`.
- **Tests to add:** 80-node snapshot where target is at index 75 (clickable + labeled) still survives cap; `"ok"` does not match `"booking"`.
- **Commands to verify:** `cd mobile/android && ./gradlew testDebugUnitTest`
- **Dependencies:** None.
- **Out of scope:** Multi-page scrolling when target is genuinely off-screen.

### `P-03`: Fix `safety/policy.py` Substring False Positives, Add Tamil/Hindi Terms & `BLOCKED` Tier `[NO_DEVICE]`
- **Why now:** `policy.py` flags `"display"`/`"laptop"` via `"pay"`/`"otp"` substrings and has zero Tamil/Hindi coverage.
- **Files to touch:**
  - `backend/app/safety/policy.py`
  - `backend/app/agent/nodes/safety.py`
  - `backend/tests/agent/test_agent_p8.py`
- **Acceptance criteria:**
  - `compute_risk_tier` uses word-boundary regexes; `"Display"`, `"Laptop"`, `"Prepaid"` return `"none"`.
  - `_HIGH_RISK_LABELS`, `REFUSE_INTENTS`, and `_REFUSE_PATTERNS` include Tamil and Hindi payment/OTP/password phrases.
  - `BLOCKED` tier added for system-critical settings (accessibility, developer options, device admin).
- **Tests to add:** Parametrized tests in `test_agent_p8.py` for false positives (`"Display"`, `"Laptop"`) and Tamil/Hindi refusals.
- **Commands to verify:** `cd backend && ruff check . && pytest tests/agent/test_agent_p8.py -q`
- **Dependencies:** None.
- **Out of scope:** ML-based scam classifier.

### `P-04`: Fix `TokenStore` 80% Refresh, Persist `deviceJwt`, and Fix `BackendClient` `sensitive` Flag `[NO_DEVICE]`
- **Why now:** `TokenStore` never refreshes at 80% lifetime, `deviceJwt` is lost on every app restart, and `BackendClient.kt:140` hardcodes `sensitive = false`.
- **Files to touch:**
  - `mobile/android/app/src/main/kotlin/ai/saarthi/net/TokenStore.kt`
  - `mobile/android/app/src/main/kotlin/ai/saarthi/net/BackendClient.kt`
  - `mobile/android/app/src/main/kotlin/ai/saarthi/voice/WisprStreamer.kt`
  - `mobile/android/app/src/test/kotlin/ai/saarthi/voice/VoicePipelineTest.kt`
- **Acceptance criteria:**
  - `TokenStore.store(token, expiresAtMs, issuedAtMs)` exposes `needsRefresh(nowMs)` returning `true` at ≥ 80% elapsed lifetime.
  - `WisprStreamer` invokes `onRefreshToken` on 401 and retries once.
  - `BackendClient` refuses to serialize `RedactedSnapshot` if `s.isSensitive == true` (fail-closed) and persists `deviceJwt` via a `SharedPreferences` / `EncryptedSharedPreferences` store.
- **Tests to add:** `TokenStore` 80% boundary unit test; `BackendClient` sensitive-snapshot rejection test.
- **Commands to verify:** `cd mobile/android && ./gradlew testDebugUnitTest`
- **Dependencies:** None.
- **Out of scope:** Play Integrity attestation.

### `P-05`: Backend Security & Usage Anomaly Wiring (`/devices/register`, CORS, `ratelimit.py`) `[NO_DEVICE]`
- **Why now:** `/v1/devices/register` is unthrottled, CORS allows `*` with credentials, and `check_and_enforce_usage_anomaly` is dead code.
- **Files to touch:**
  - `backend/app/main.py`
  - `backend/app/api/v1/devices.py`
  - `backend/app/api/v1/voice.py`
  - `backend/app/core/ratelimit.py`
  - `backend/tests/api/test_api_p3.py`
- **Acceptance criteria:**
  - `allow_credentials=False` when `allow_origins=["*"]` (or restrict origins via `Settings`).
  - `/v1/devices/register` enforces per-IP/minute rate limit (429 `RATE_LIMITED`).
  - `/v1/voice/token` invokes `check_and_enforce_usage_anomaly(db, install_id)` and rejects revoked installs.
- **Tests to add:** Rate-limit test on `/v1/devices/register` and anomaly revocation triggered via `/v1/voice/token`.
- **Commands to verify:** `cd backend && ruff check . && pytest tests/api/test_api_p3.py -q`
- **Dependencies:** None.
- **Out of scope:** Google Play Integrity server verification.

### `P-06`: Wire Alembic Migrations & Remove `create_all` in Non-Test Environments `[NO_DEVICE]`
- **Why now:** `init_db()` runs `Base.metadata.create_all`, risking schema drift against `0001_initial.sql` and `0002_nav_kb.sql`.
- **Files to touch:**
  - `backend/alembic.ini` (new)
  - `backend/alembic/env.py` (new)
  - `backend/app/db/database.py`
- **Acceptance criteria:**
  - `alembic upgrade head` applies `0001_initial.sql` & `0002_nav_kb.sql` cleanly on Postgres.
  - `init_db()` only runs `create_all` when `settings.app_env == "test"`.
- **Tests to add:** Smoke check verifying Alembic metadata matches `models.Base.metadata`.
- **Commands to verify:** `cd backend && ruff check . && alembic check`
- **Dependencies:** None.
- **Out of scope:** Data backfill scripts.

### `P-07`: Release Signing, R8 Minify, Network Security Config & CI Hardening `[NO_DEVICE]`
- **Why now:** `build.gradle.kts` signs release with debug key, disables R8, has no `network_security_config.xml`, and CI hides `mypy` errors with `|| true` and skips Gradle.
- **Files to touch:**
  - `mobile/android/app/build.gradle.kts`
  - `mobile/android/app/src/main/res/xml/network_security_config.xml` (new)
  - `mobile/android/app/src/main/AndroidManifest.xml`
  - `.github/workflows/ci.yml`
- **Acceptance criteria:**
  - Release build uses env/properties keystore (no debug key fallback) and `isMinifyEnabled = true`.
  - `network_security_config.xml` blocks cleartext in release while allowing `10.0.2.2`/`localhost` in debug.
  - `.github/workflows/ci.yml` runs `mypy app` without `|| true` and adds `./gradlew testDebugUnitTest`.
- **Tests to add:** N/A (CI + build config).
- **Commands to verify:** `cd mobile/android && ./gradlew testDebugUnitTest assembleRelease`
- **Dependencies:** None.
- **Out of scope:** Play Console upload.

### `P-08`: Implement WhatsApp `[contact]`/`[message]` Redaction & `RedactedElement.checked` Parity `[NO_DEVICE]`
- **Why now:** `Redactor.kt` docstring promises `[contact]`/`[message]` redaction that isn't implemented, and `PostconditionEvaluator.kt` ignores `ElementState.checked`.
- **Files to touch:**
  - `mobile/android/app/src/main/kotlin/ai/saarthi/screen/Redactor.kt`
  - `mobile/android/app/src/main/kotlin/ai/saarthi/screen/RedactedSnapshot.kt`
  - `mobile/android/app/src/main/kotlin/ai/saarthi/screen/ScreenNormalizer.kt`
  - `mobile/android/app/src/main/kotlin/ai/saarthi/resolve/PostconditionEvaluator.kt`
  - `mobile/android/app/src/test/kotlin/ai/saarthi/screen/ScreenPerceptionTest.kt`
  - `mobile/android/app/src/test/kotlin/ai/saarthi/resolve/GuidanceAndOverlayTest.kt`
- **Acceptance criteria:**
  - WhatsApp chat-row viewIds (`conversations_row_contact_name`, `conversations_row_message`) are masked to `[contact]` / `[message]`.
  - `RedactedElement` carries `checked: Boolean?` and `PostconditionEvaluator.ElementState` checks it identically to `verify.py`.
- **Tests to add:** Shared `postconditions.json` fixture test in Kotlin + WhatsApp row redaction test.
- **Commands to verify:** `cd mobile/android && ./gradlew testDebugUnitTest`
- **Dependencies:** `P-02`.
- **Out of scope:** Gemini Vision redaction.

---

## Batch 2 — Integration & Mobile Wiring (`[NO_DEVICE]` unit tests, then `[NEEDS_DEVICE]`)

### `P-09`: Implement L2 Wispr REST & L3 Android `SpeechRecognizer` in `FallbackRecognizer` + Wire `VoiceController` `[NO_DEVICE]` -> `[NEEDS_DEVICE]`
- **Why now:** Voice capture and fallbacks are currently disconnected from the UI and accessibility service.
- **Files to touch:**
  - `mobile/android/app/src/main/kotlin/ai/saarthi/voice/FallbackRecognizer.kt`
  - `mobile/android/app/src/main/kotlin/ai/saarthi/voice/VoiceController.kt`
  - `mobile/android/app/src/main/kotlin/ai/saarthi/accessibility/SaarthiAccessibilityService.kt`
  - `mobile/lib/features/conversation/chat_screen.dart`
- **Acceptance criteria:**
  - `VoiceController` is instantiated in a `microphone`-type FGS, wired to `MicBubbleView` and `ChatScreen` mic button.
  - `FallbackRecognizer` executes L2 Wispr REST (OkHttp) on WS failure and L3 Android `SpeechRecognizer` when circuit breaker trips.
- **Tests to add:** MockWebServer test for L1 WS -> L2 REST -> L3 circuit breaker.
- **Commands to verify:** `cd mobile/android && ./gradlew testDebugUnitTest`
- **Dependencies:** `P-04`.
- **Out of scope:** Live Wispr accuracy tuning.

### `P-10`: Complete Onboarding Steps (`G1`, `G2`, `B2`, Consent API) & Sync Preferences `[NO_DEVICE]` -> `[NEEDS_DEVICE]`
- **Why now:** Onboarding skips restricted-settings guidance, battery/OEM step, Tamil TTS check, and never persists user consent to the backend.
- **Files to touch:**
  - `mobile/lib/features/onboarding/onboarding_screen.dart`
  - `mobile/lib/features/preferences/preferences_screen.dart`
  - `mobile/lib/core/backend_api.dart`
  - `backend/app/api/v1/devices.py` (add `POST /v1/devices/consent`)
  - `mobile/test/onboarding_test.dart`
- **Acceptance criteria:**
  - Onboarding includes Android 13+ restricted-settings walkthrough, battery optimization step, and `TtsSpeaker.isTamilAvailable()` check.
  - Tapping "I agree, continue" writes a `Consent` row on the backend; "Not now" writes nothing.
  - `PreferencesScreen` loads/saves via `GET/PUT /v1/preferences`.
- **Tests to add:** Widget tests for all new onboarding steps and preference persistence.
- **Commands to verify:** `cd mobile && flutter test && cd ../backend && pytest tests/api/test_api_p3.py -q`
- **Dependencies:** `P-05`.
- **Out of scope:** OEM-specific Xiaomi/Vivo autostart deep-link matrix.

### `P-11`: Add `PHONE_STATE` & `ACTION_SCREEN_OFF` Receivers + `FLAG_SECURE` Guard `[NEEDS_DEVICE]`
- **Why now:** `SessionCoordinator.State.PAUSED` is never triggered by incoming calls (`F1`) or screen-off (`F2`), and `FLAG_SECURE` windows (`I4`) are not detected.
- **Files to touch:**
  - `mobile/android/app/src/main/kotlin/ai/saarthi/accessibility/SaarthiAccessibilityService.kt`
  - `mobile/android/app/src/main/kotlin/ai/saarthi/session/SessionCoordinator.kt`
- **Acceptance criteria:**
  - Incoming call or screen-off transitions `SessionCoordinator` to `PAUSED`, stops mic/TTS, hides highlight, and prompts resume on return.
  - `FLAG_SECURE` window triggers `SENSITIVE_HOLD`.
- **Tests to add:** Unit test for `SessionCoordinator` pause/resume transitions.
- **Commands to verify:** `cd mobile/android && ./gradlew testDebugUnitTest` + manual device check.
- **Dependencies:** `P-01`, `P-09`.
- **Out of scope:** Call audio routing.

---

## Batch 3 — Live Service & Physical Device Verification (`[NEEDS_API_KEY]`, `[NEEDS_DEVICE]`)

### `P-12`: Replace Duplicated `eval/report.py` Loops with 50+ Distinct Snapshots & Run Live Gemini/Wispr Spikes (`S1`–`S6`) `[NEEDS_API_KEY]` `[NEEDS_DEVICE]`
- **Why now:** All 6 spikes (`S1`–`S6`) are `PENDING` and `eval/report.py` repeats identical fixtures to inflate its count to 59.
- **Files to touch:**
  - `eval/report.py`
  - `eval/speech/utterances.csv`
  - `spikes/RESULTS.md`
  - `docs/decisions.md`
  - `backend/app/recipes/whatsapp/font_size_v2.json`
- **Acceptance criteria:**
  - `eval/report.py` evaluates ≥ 50 **distinct** snapshot/utterance test cases (no `for _ in range(N)` duplication).
  - `spikes/RESULTS.md` records measured numbers for `S1`–`S6` on at least 2 physical Android phones (EN + TA UI) with real Wispr + Gemini keys.
  - Real Tamil UI labels from `S4` are verified in `font_size_v2.json`.
- **Tests to add:** Regression snapshot fixtures under `eval/screens/`.
- **Commands to verify:** `python eval/report.py && python eval/speech/run_wispr_eval.py --summary`
- **Dependencies:** `P-01`, `P-02`, `P-09`, `P-10`, `P-11`.
- **Out of scope:** Post-MVP P2/P3 backlog items (scam explainer, Hindi/Telugu/Malayalam Wispr evals).
