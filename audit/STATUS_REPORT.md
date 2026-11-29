# Saarthi AI — Implementation-Status Audit Report

**Audit date:** 2026-11-29  
**Scope:** Read-only audit of the Saarthi AI monorepo (`backend/`, `mobile/`, `eval/`, `scripts/`, `spikes/`, `saarthi-docs/`).  
**Ground rule:** Scores reflect code and test/device evidence directly observed in files and tool output; documentation claims (`eval/p1_checklist.md`, `eval/REPORT.md`, `implementation.md`) are not treated as proof.

---

## 1. Executive Summary

### Weighted Overall Scores
| Metric | Score | Weighting Method |
|---|---:|---|
| **Overall Code-Complete %** | **51.5%** | Weighted average across groups A–K: Core runtime (A Voice 12%, B Screen 12%, C Privacy 10%, D Resolution/Overlay 12%, E Session 8%, F Agent 14%, H Backend 10%, I Flutter 10%), KB (G 5%), Product/Ops (J 3%, K 4%) |
| **Overall Verified %** | **21.4%** | Same group weights; capped at **40%** for mocked unit tests and **0–70%** for offline/contract tests because **zero** physical-device or live-service runs exist (`spikes/RESULTS.md` has all 6 spikes `PENDING`) |

### Top 5 Risks
1. **Unwired Voice Capture & Missing Fallback Execution (Group A):** `VoiceController.kt` is never instantiated in `SaarthiAccessibilityService.kt` or `FloatingOverlayService.kt`, has no `microphone`-type foreground service, and never uses its `FallbackRecognizer` parameter. `FallbackRecognizer.kt` is a 34-line state counter with **no** L2 Wispr REST client and **no** L3 Android `SpeechRecognizer`. `ChatScreen` (`chat_screen.dart:46,153-179`) only shows a static `"Listening…"` banner without recording audio.
2. **Safety Policy Substring False Positives & Tamil/Hindi Blind Spot (Group C/F):** `backend/app/safety/policy.py:41` uses raw substring matching on English-only terms (`"pay"` matches `"display"`, `"repay"`, `"prepaid"`; `"otp"` matches `"laptop"`, `"desktop"`). Zero Tamil or Hindi terms exist in `_HIGH_RISK_LABELS`, `REFUSE_INTENTS`, or `_REFUSE_PATTERNS`. `FLAG_SECURE` is not checked anywhere on Android.
3. **Unauthenticated Device Registration, Ephemeral JWTs & Broken 80% Refresh (Group A/H):** `POST /v1/devices/register` (`devices.py:40-66`) has no Play Integrity attestation, rate limit, or abuse control; `CORS` allows `["*"]` with `allow_credentials=True` (`main.py:36-42`). On Android, `BackendClient.kt:30` stores `deviceJwt` only in memory (re-registers every launch), and `TokenStore.kt:18-23` does **not** implement the 80% lifetime refresh (only checks `lifetime > 0`).
4. **Play Store Accessibility Declaration & Release Build Gaps (Group K):** `saarthi_accessibility.xml:5,7` declares `android:canTakeScreenshot="true"` and `flagRequestEnhancedWebAccessibility`, neither of which is used anywhere in Kotlin. Meanwhile `flagIncludeNotImportantViews` is missing. Release builds (`mobile/android/app/build.gradle.kts:25-28`) sign with the **debug** key and leave R8/minify disabled.
5. **Zero Physical-Device or Live-Service Verification (Group K):** All 6 Day-0 spikes (`S1`–`S6`) in `spikes/RESULTS.md` are `PENDING`, `eval/REPORT.md` lists all device/live metrics as `PENDING DEVICE` / `PENDING S1`, and `eval/report.py:74-192` loops over identical fixtures (`range(10)`, `range(8)`, `range(5)`) to report 59 offline cases.

### Top 5 Quick Wins
1. **Fix `TokenStore.kt` 80% refresh & persist `deviceJwt`** in `EncryptedSharedPreferences` (`~80` lines).
2. **Remove unused `canTakeScreenshot` & `flagRequestEnhancedWebAccessibility` and add `flagIncludeNotImportantViews`** in `saarthi_accessibility.xml` and `SaarthiAccessibilityService.kt` (`~10` lines).
3. **Replace substring matching in `policy.py` with word-boundary regexes + Tamil/Hindi refusal/risk terms** (`~60` lines).
4. **Wire `check_and_enforce_usage_anomaly` into `/v1/voice/token` & `/v1/sessions/{id}/events`** and add IP rate-limiting on `/v1/devices/register` (`~50` lines).
5. **Add `network_security_config.xml` (release HTTPS-only) and proper release signing/R8 config** in `build.gradle.kts` (`~40` lines).

---

## 2. Step 2 Command Results

| Command | Result | Notes |
|---|---|---|
| `python --version; pip --version; poetry --version; flutter --version; java -version` | Partial (`Python 3.12.5`, `pip 26.1`) | `poetry` and `flutter` not installed in environment |
| `cd backend; pip install python-jose passlib mypy --dry-run` | Failed (Exit 1) | Offline sandbox blocks `pypi.org` (`NameResolutionError`) |
| `cd backend; ruff check .` | **PASSED** (Exit 0) | `All checks passed!` |
| `cd backend; mypy app` | Not run (Exit 1) | `mypy` binary not installed in environment (CI hides failures with `mypy app \|\| true`) |
| `cd backend; python -m pytest -q` | Collection Error (Exit 1) | 3 test modules (`test_e2e_events.py`, `test_style_p10.py`, `test_api_p3.py`) failed collection: `ModuleNotFoundError: No module named 'jose'` |
| `cd backend; python -m pytest tests/contract/test_schemas.py -v` | **PASSED** (16/16 in 0.66s) | Real Pydantic schema & fixture round-trip tests pass |
| `cd backend; python -m pytest tests/test_log_lint.py tests/nav/test_nav_phase1.py -v` | Partial (2 sync passed, hung on async) | `test_no_forbidden_fields_in_log_statements` & `test_migration_0002_nav_kb_has_pgvector_tables_keys_and_indexes` passed; `@pytest.mark.asyncio` tests hung in Windows sandbox |
| `python -c "import asyncio; asyncio.run(asyncio.sleep(0.01))"` | Hung (cancelled) | Python `asyncio` event loop hangs in this Windows sandbox, blocking all `@pytest.mark.asyncio` tests and `eval/report.py` |
| `python eval/report.py` | Hung (cancelled) | Uses `asyncio.run(...)`; static inspection shows 59 cases (inflated by `range(10)`, `range(8)`, `range(5)` loops) |
| `python scripts/check_secrets.py` | **PASSED** (Exit 0) | `OK: no secret patterns detected.` |
| `flutter analyze` / `flutter test` / `./gradlew testDebugUnitTest` / `./gradlew assembleRelease` | Not run | `flutter` SDK not installed in environment; Android/Gradle not run |

---

## 3. Feature-by-Feature Audit (Groups A–K)

### Group A — Voice Pipeline (Weight: 12%)
| Feature | Code % | Verified % | Evidence (`path:lines`) | Gaps | Risk | Effort |
|---|---:|---:|---|---|---:|---:|
| Mic capture (`AudioRecord` + FGS) | 40% | 25% | `VoiceController.kt:18-150`, `AndroidManifest.xml:6` | `VoiceController` is never instantiated anywhere; no `foregroundServiceType="microphone"` service exists | H | M |
| VAD (adaptive end-silence, late start, tap) | 50% | 40% | `Vad.kt:11-76`, `VoicePipelineTest.kt:33-58` | Fixed `1_400L` ms `endSilenceMs`; adaptive 1.0–2.0 s (`A3`) and Silero/WebRTC VAD missing | M | M |
| Packetizer (1 s PCM16 + RMS) | 90% | 40% | `Packetizer.kt:10-64`, `VoicePipelineTest.kt:12-30` | Unit tested on synthetic arrays; no device audio test | L | S |
| Wispr streaming (`WisprStreamer`) | 45% | 0% | `WisprStreamer.kt:21-111` | `onRefreshToken` never called on 401; no 4 s commit timeout; no context biasing; no fake-WS unit test | H | M |
| REST fallback & circuit breaker | 25% | 40% | `FallbackRecognizer.kt:7-34`, `VoicePipelineTest.kt:69-77` | Only state counter implemented; L2 Wispr REST HTTP call & L3 Android `SpeechRecognizer` absent; unused by `VoiceController` | H | L |
| Token mint/refresh (`TokenStore`) | 35% | 0% | `TokenStore.kt:14-36`, `voice.py:24-82` | `hasValidToken()` checks `lifetime > 0` instead of 80% lifetime; no `TokenStore` tests; `deviceJwt` not persisted | H | S |
| TTS (Tamil/Hindi/English) | 75% | 0% | `TtsSpeaker.kt:19-138` | Pre-warm, ducking focus, chunking, replay cache implemented; `SaarthiAccessibilityService` calls it, but zero device/unit tests | M | S |
| Control grammar | 75% | 40% | `ControlGrammar.kt:16-60`, `VoicePipelineTest.kt:61-66` | Word-count ≤ 4 + token ratio ≥ 0.85 implemented for EN/TA/romanized; missing Hindi phrases & `LOUDER` handler | L | S |
| Barge-in (half-duplex) | 50% | 0% | `VoiceController.kt:53-57`, `TtsSpeaker.kt:70` | `startListening` calls `ttsSpeaker.stop()`, `TtsSpeaker` checks `isListeningCheck()`; `VoiceController` not wired | M | S |
| Typed fallback | 65% | 30% | `chat_screen.dart:180-378`, `backend_api.dart:73-150` | Chat text input works with offline fallback plans, but voice mic button in `ChatScreen` is a stub | M | S |

### Group B — Screen Perception (Weight: 12%)
| Feature | Code % | Verified % | Evidence (`path:lines`) | Gaps | Risk | Effort |
|---|---:|---:|---|---|---:|---:|
| Accessibility service | 70% | 0% | `SaarthiAccessibilityService.kt:47-250`, `saarthi_accessibility.xml:1-9` | Missing `flagIncludeNotImportantViews`; declares unused `canTakeScreenshot` & `flagRequestEnhancedWebAccessibility`; no device test | H | S |
| Normalizer | 60% | 40% | `ScreenNormalizer.kt:11-111`, `ScreenPerceptionTest.kt:29-45` | Role mapping/wrapper collapse live in service tree walker; `ScreenNormalizer` takes `RawNode` list without prioritizing | M | M |
| Element cap & prioritisation | 40% | 40% | `ScreenNormalizer.kt:44-46` | `visibleNodes.take(MAX_ELEMENTS)` truncates in tree order — **no prioritisation** of clickable/labeled/on-screen nodes | H | S |
| Screen signature & debouncer | 75% | 40% | `ScreenSignature.kt`, `EventDebouncer.kt`, `ScreenPerceptionTest.kt:48-62` | Debounces own package & rapid bursts; not tested on live WhatsApp typing bursts | L | S |
| Popups / other windows | 60% | 0% | `SaarthiAccessibilityService.kt:38-45`, `saarthi_accessibility.xml:5` | `flagRetrieveInteractiveWindows` set; multi-window merge in service not verified on device | M | M |
| IME detection | 50% | 0% | `ScreenNormalizer.kt:39,84`, `CardPlacement.kt:50-58` | `imeVisible` parameter exists, `CardPlacement` handles it, but live keyboard height/visibility wiring unverified | M | S |
| Scroll hints | 65% | 40% | `OverlayManager.kt:38,128`, `resolve.py:114-122`, `test_schemas.py` | `ScrollHintDirective` & `OffScreenDirection` exist; off-screen arrow behavior unverified on device | M | S |
| `FLAG_SECURE` handling | 0% | 0% | `AndroidManifest.xml`, `SaarthiAccessibilityService.kt` | **No evidence found** of `FLAG_SECURE` window detection or visual-fallback suppression | H | S |

### Group C — Privacy on Device (Weight: 10%)
| Feature | Code % | Verified % | Evidence (`path:lines`) | Gaps | Risk | Effort |
|---|---:|---:|---|---|---:|---:|
| Redactor (PII, OTP, passwords) | 60% | 40% | `Redactor.kt:21-53`, `ScreenNormalizer.kt:49-62`, `ScreenPerceptionTest.kt:13-26` | Phone/card/Aadhaar/IFSC/UPI/email/OTP/password implemented; **WhatsApp `[contact]` / `[message]` row redaction from docstring is missing** | H | M |
| Deny-listed packages | 75% | 40% | `ScreenNormalizer.kt:15-20`, `policy.py:16-22` | 4 UPI/banking packages in Kotlin, 5 in Python (Amazon Shopping missing on Android); hardcoded, not remote-config | M | S |
| `RedactedSnapshot` compile-time guarantee | 75% | 40% | `RedactedSnapshot.kt`, `BackendClient.kt:71,98` | `BackendClient` only accepts `RedactedSnapshot`; however `BackendClient.kt:140` hardcodes `put("sensitive", false)` | M | S |
| Nothing raw leaves device | 65% | 20% | `BackendClient.kt:134-159`, `test_log_lint.py:1-49` | `test_log_lint.py` only scans `backend/app` kwargs/constants, not `mobile/` logs or exception messages | H | S |

### Group D — Resolution & Guidance (Weight: 12%)
| Feature | Code % | Verified % | Evidence (`path:lines`) | Gaps | Risk | Effort |
|---|---:|---:|---|---|---:|---:|
| `StepResolver` | 65% | 40% | `StepResolver.kt:19-96`, `GuidanceAndOverlayTest.kt:21-60` | Exact/fuzzy/viewId/role/region scoring works; raw `c.contains(l)` causes short-label false positives; runs on capped 60-element list | H | S |
| Ambiguity handling | 75% | 40% | `StepResolver.kt:49-54`, `GuidanceAndOverlayTest.kt:35-36` | Returns `AMBIGUOUS` when `bestScore - secondScore < 0.15f`; caller handling on device unverified | M | S |
| Postcondition evaluation | 65% | 40% | `PostconditionEvaluator.kt:9-75`, `verify.py:19-71`, `postconditions.json` | All 4 variants present, but `ElementState.checked` is **never checked** on Android (`RedactedElement` lacks `checked`) | M | S |
| Overlay highlight | 75% | 0% | `OverlayManager.kt:26-160` | Two-window `TYPE_ACCESSIBILITY_OVERLAY` + `HighlightCanvasView` built; zero device checks (`S5` pending) | H | M |
| Step card placement | 80% | 40% | `CardPlacement.kt:8-261`, `GuidanceAndOverlayTest.kt:87-120` | Collision avoidance (`+ 24 dp`), keyboard avoidance, pill fallback unit tested | M | S |
| Mic bubble | 70% | 0% | `OverlayManager.kt:63-116`, `MicBubbleView.kt` | Draggable 60 dp bubble implemented; tapping only toggles card or launches `MainActivity` (doesn't start voice) | H | S |
| Notch / dark-mode handling | 60% | 40% | `CardPlacement.kt:11-67`, `OverlayManager.kt:86,149` | Cutout insets handled in `CardPlacement`; dark mode (`#FFB300` + dark outline) unverified on device (`C10`) | M | S |
| Target-moved re-anchor | 50% | 0% | `SaarthiAccessibilityService.kt:54,118-122` | 150 ms debounced re-anchor runnable exists; `node.refresh()` behavior unverified on device (`D5`) | M | S |

### Group E — Session & Control (Weight: 8%)
| Feature | Code % | Verified % | Evidence (`path:lines`) | Gaps | Risk | Effort |
|---|---:|---:|---|---|---:|---:|
| `SessionCoordinator` state machine | 65% | 40% | `SessionCoordinator.kt:9-223`, `GuidanceAndOverlayTest.kt:63-84` | 13 states + transition table implemented; **no `PHONE_STATE` or `ACTION_SCREEN_OFF` BroadcastReceiver** to trigger `PAUSED` (F1/F2) | H | M |
| Stale-event handling | 75% | 40% | `SessionCoordinator.kt:211-221`, `sessions.py:284-287`, `test_api_p3.py` | Both backend (`409 STALE_EVENT`) and Android (`acceptDirective`) enforce `event_seq` & `snapshot_id` | L | S |
| Assist / "Do it for me" path | 75% | 40% | `SessionCoordinator.kt:50,215-219`, `SaarthiHostApiImpl.kt:55-56` | Restricted to `OPEN_APP` + `localYesConfirmed` | L | S |

### Group F — Agent Backend (Weight: 14%)
| Feature | Code % | Verified % | Evidence (`path:lines`) | Gaps | Risk | Effort |
|---|---:|---:|---|---|---:|---:|
| Graph & nodes (`intent`, `plan`, `confirm`, `resolve`, `verify`, `recover`, `safety`, `respond`) | 75% | 40% | `graph.py:19-95`, `intent.py`, `plan.py`, `resolve.py`, `verify.py`, `recover.py`, `safety.py`, `respond.py` | All nodes wired via LangGraph; `clarify_node` is registered in graph (`graph.py:55`) but has no incoming edges; `sessions.py:293` bypasses graph when `gemini_api_key == "ci-placeholder"` | M | S |
| Failure / directive limits | 85% | 40% | `recover.py:16-18,55-78`, `test_agent_p8.py` | `MAX_REPLANS_PER_TASK=1`, `MAX_FAILURES_PER_STEP=3`, `MAX_DIRECTIVES_PER_TASK=25` enforced | L | S |
| Prompt versioning | 50% | 0% | `prompts/system_v1.py:4`, `prompts/messages.py:1-196` | `PROMPT_VERSION = "v1"` defined, not logged to `task_runs` or `step_events` | L | S |
| Multilingual & Tanglish handling | 60% | 40% | `intent.py:43-50`, `messages.py:4-196`, `test_intent.py` | `ta_mixed`/`ta`/`en`/`hi` catalogue complete; `safety/policy.py` is English-only; `intent_node` ignores `detected_language` | H | M |

### Group G — Navigation Knowledge Base (Weight: 5%)
| Feature | Code % | Verified % | Evidence (`path:lines`) | Gaps | Risk | Effort |
|---|---:|---:|---|---|---:|---:|
| KB schema & importer | 75% | 40% | `0002_nav_kb.sql`, `importer.py:1-532`, `test_nav_phase1.py` | Idempotent recipe import + schemas tested against SQLite | L | S |
| Graph & pathfinding | 75% | 40% | `graph.py:1-357`, `test_nav_phase1.py` | Dijkstra pathfinding with `verified_count` / `fail_count` cost | L | S |
| Search / embeddings | 70% | 40% | `search.py:1-198`, `gemini.py:72-122` | Hybrid lexical + Gemini `text-embedding-004`; `recipes/loader.py:28` still keyword-only | M | S |
| Crawler (debug-only) | 50% | 40% | `CrawlerTreeTools.kt`, `CrawlerPhase2Test.kt` | Present in `mobile/android/.../crawl/`; no device crawl traces in `eval/screens/` | M | M |
| Labeller & PII ingest guard | 75% | 40% | `labeller.py:1-455`, `ingest.py:1-262`, `test_ingest_label.py` | Server-side PII regex + UI vocab guard + Gemini labeller implemented; async tests hung in sandbox | L | S |
| Recipes (WhatsApp font, Android display) | 75% | 40% | `font_size_v2.json:1-140`, `display_font_size_v1.json:1-75` | Validated against `Plan` schema; Tamil labels not yet verified against physical Tamil-UI phone (`S4`) | M | S |

### Group H — Backend Platform (Weight: 10%)
| Feature | Code % | Verified % | Evidence (`path:lines`) | Gaps | Risk | Effort |
|---|---:|---:|---|---|---:|---:|
| Core endpoints (`/devices`, `/voice`, `/sessions`, `/preferences`, `/health`) | 75% | 40% | `devices.py`, `voice.py`, `sessions.py`, `preferences.py`, `health.py`, `test_api_p3.py` | `/devices/register` unauthenticated & unthrottled; `Consent` table never written by API; `StepEvent.latency_ms` hardcoded `0` | H | M |
| Auth & JWT | 60% | 40% | `auth.py:18-58`, `test_api_p3.py` | HS256 30-day JWT; no attestation on register; `CORS` `["*"]` + `allow_credentials=True` (`main.py:36-42`) | H | S |
| Rate limits & usage anomaly | 60% | 40% | `voice.py:49-56`, `ratelimit.py:20-80`, `test_style_p10.py` | Daily mint/audio caps enforced in `/voice/token`; `check_and_enforce_usage_anomaly` is **never called** by any endpoint | H | S |
| DB models & migrations | 45% | 20% | `models.py:1-412`, `database.py:53-56`, `migrations/0001_initial.sql`, `0002_nav_kb.sql` | **Alembic not wired up** (`alembic.ini` missing); `init_db()` runs `Base.metadata.create_all` | H | M |
| Logging & error contract | 75% | 40% | `logging.py:1-58`, `errors.py:1-65`, `test_log_lint.py` | Structured JSON logging + 6 error codes; `_StubLogger` fallback if `structlog` missing | L | S |
| Config, secrets & Docker/Compose | 65% | 40% | `config.py:8-43`, `docker-compose.yml:1-42`, `Dockerfile` | `docker-compose.yml:30` sets default `JWT_SECRET` dev fallback; `gemini_model` defaults to `gemini-3.5-flash-lite` | M | S |

### Group I — Flutter App (Weight: 10%)
| Feature | Code % | Verified % | Evidence (`path:lines`) | Gaps | Risk | Effort |
|---|---:|---:|---|---|---:|---:|
| Onboarding (6 steps) | 45% | 40% | `onboarding_screen.dart:19-180`, `onboarding_test.dart` | **Missing:** Android 13+ restricted-settings walkthrough (`G1`), battery-optimization + OEM autostart step (`G2`), Tamil TTS check (`B2`), and backend `Consent` persistence | H | M |
| Home screen | 75% | 40% | `home_screen.dart:15-334`, `preferences_history_test.dart:41-55` | Big mic, quick actions, language selector, C1 re-enable card built; mic launches `ChatScreen` without audio capture | M | S |
| Chat / Plan-Confirm | 60% | 0% | `chat_screen.dart:22-378`, `backend_api.dart:57-297` | Text chat + offline fallback plans + `Start Guidance` work; `_listening` banner is a UI stub; `_baseCandidates` hardcoded to `10.0.2.2`/`localhost` | H | M |
| Preferences & History | 55% | 40% | `preferences_screen.dart:1-135`, `history_screen.dart:1-66`, `preferences_history_test.dart` | Both UIs exist, but **neither reads/writes backend `/v1/preferences` or local history** (pure ephemeral widget state) | M | M |
| Language switching | 85% | 40% | `app_language.dart`, `onboarding_test.dart`, `preferences_history_test.dart` | Single-language EN/TA/HI switching works cleanly across screens | L | S |
| Pigeon bridge | 25% | 0% | `pigeons/saarthi.dart:1-177`, `saarthi_bridge.dart:1-89`, `SaarthiHostApiImpl.kt:1-148` | `pigeons/saarthi.dart` exists, but **Pigeon codegen was never run** (`mobile/lib/platform/` absent); uses manual `MethodChannel` | M | M |

### Group J — Product Features from Concept (Weight: 3%)
| Feature | Code % | Verified % | Evidence (`path:lines`) | Gaps | Risk | Effort |
|---|---:|---:|---|---|---:|---:|
| Scam awareness | 0% | 0% | `implementation.md:569` | **No evidence found** outside `implementation.md` post-MVP backlog | L | L |
| Emergency contacts / 112 | 25% | 40% | `safety.py:10,53-60` | Backend `safety_node` replies with 112 guidance for English emergency keywords; no emergency contacts feature | L | M |
| Repeat / slower explanations | 75% | 0% | `TtsSpeaker.kt:92-99`, `ControlGrammar.kt:21-22` | `repeat()` and `slower()` implemented in `TtsSpeaker`; voice trigger not wired end-to-end | M | S |
| Adaptive simplicity | 0% | 0% | — | **No evidence found** | L | L |

### Group K — Quality & Ops (Weight: 4%)
| Feature | Code % | Verified % | Evidence (`path:lines`) | Gaps | Risk | Effort |
|---|---:|---:|---|---|---:|---:|
| Unit / contract / e2e tests | 60% | 40% | `backend/tests/`, `mobile/test/`, `mobile/android/app/src/test/` | 16 contract tests pass; `jose` missing in offline env; all agent/API tests mock Gemini/Wispr; `chat_screen_test.dart` not run | M | M |
| Offline eval harness (`eval/report.py`) | 40% | 0% | `eval/report.py:31-242`, `eval/REPORT.md` | Repeats identical fixtures in loops (`range(10)`, `range(8)`, `range(5)`) to hit 59 cases; hung on `asyncio.run` in sandbox | M | M |
| Live-model & speech eval | 25% | 0% | `eval/speech/run_wispr_eval.py`, `spikes/RESULTS.md` | CSV runner script exists, but `S1`–`S6` are all `PENDING`; no live Gemini/Wispr eval run | H | M |
| Latency metrics | 25% | 0% | `sessions.py:326` | `StepEvent.latency_ms` hardcoded to `0`; no segment latency instrumentation | M | M |
| CI pipeline | 65% | 40% | `.github/workflows/ci.yml:1-93` | Runs `ruff`, `pytest`, `check_secrets.sh`, `flutter analyze/test`; hides `mypy` failures with `\|\| true`; **no Android Gradle job** | M | S |
| Release signing & R8 | 25% | 0% | `mobile/android/app/build.gradle.kts:25-29` | Release build signs with `debug` key; R8/minify not enabled; no `network_security_config.xml` | H | S |
| Secret scanning | 85% | 70% | `scripts/check_secrets.py`, `scripts/check_secrets.sh` | Runs and passes on repo (`OK: no secret patterns detected.`) | L | S |
| Privacy / consent / deletion flows | 50% | 40% | `devices.py:69-78`, `onboarding_screen.dart:20-46` | `DELETE /devices/me` cascades + revokes Wispr; onboarding consent **never persisted** to backend | H | S |
| Play Store accessibility declaration readiness | 25% | 0% | `saarthi_accessibility.xml:5,7`, `implementation.md:573` | Unused `canTakeScreenshot` & `flagRequestEnhancedWebAccessibility` are Play-review blockers | H | S |

---

## 4. Step 4 Explicit Issue Verification

1. **`FLAG_INCLUDE_NOT_IMPORTANT_VIEWS` missing:** **CONFIRMED.** `saarthi_accessibility.xml:5` and `SaarthiAccessibilityService.kt:147-149` omit `flagIncludeNotImportantViews`. Compose/custom-drawn apps (including modern WhatsApp rows) can omit non-important wrapper/leaf text nodes, returning sparse or empty trees.
2. **`ScreenNormalizer.MAX_ELEMENTS = 60` uses `take(60)` in tree order:** **CONFIRMED.** `ScreenNormalizer.kt:44-46` filters `rawNodes.filter { it.visible }` and calls `.take(MAX_ELEMENTS)` in DFS/tree order with zero prioritization. `StepResolver.resolve` (`StepResolver.kt:34`) runs against this capped 60-element list, so targets past node 60 on long Settings/chat screens are silently dropped.
3. **`StepResolver` fuzzy/`contains` matching on short labels:** **CONFIRMED.** `StepResolver.kt:68` evaluates `tokenRatio(c, l) >= 0.85f || c.contains(l)` without word boundaries. Short labels (`"on"`, `"ok"`, `"chat"`, `"pay"`) match inside unrelated longer words (`"notifications"`, `"booking"`, `"wechat"`, `"display"`).
4. **`backend/app/safety/policy.py` substring matching, Tamil/Hindi gap, `BLOCKED` tier, `Redactor` comparison:** **CONFIRMED.**
   - `policy.py:41` uses `any(h in lower for h in _HIGH_RISK_LABELS)` — `"pay"` matches `"display"`, `"repay"`; `"otp"` matches `"laptop"`, `"desktop"`.
   - `_HIGH_RISK_LABELS`, `REFUSE_INTENTS`, and `_REFUSE_PATTERNS` (`policy.py:10-64`) are 100% English-only — zero Tamil or Hindi terms.
   - `RiskTier` (`policy.py:7`) is `Literal["none", "low", "medium", "high"]` — **no `BLOCKED` tier** for permissions, accessibility settings, or developer options.
   - Unlike `Redactor.isSensitiveOtpContext` (`Redactor.kt:49-52`), which requires both an OTP keyword **and** a digit, `policy.py:13,41` flags any label containing `"otp"` as high risk regardless of digits.
5. **`TokenStore.kt` 80% refresh & JWT persistence:** **CONFIRMED.** `TokenStore.kt:18-23` only checks `token != null && lifetime > 0` (it does not store `issuedAtMs` and never triggers 80% refresh despite the comment on line 21). `deviceJwt` (`BackendClient.kt:30`) is an in-memory `var` and `SaarthiBackendApi` (`backend_api.dart:64`) also holds `_deviceJwt` only in memory — it re-registers on every app launch.
6. **`/v1/devices/register` attestation/rate-limit, JWT, compose secrets, CORS:** **CONFIRMED.**
   - `devices.py:40-66` has no Play Integrity attestation, no rate limit, and no abuse control.
   - JWT lifetime is 30 days (`config.py:19`, `auth.py:21`).
   - `docker-compose.yml:28-30` sets default fallbacks `WISPR_ORG_KEY: dev-placeholder`, `GEMINI_API_KEY: dev-placeholder`, `JWT_SECRET: dev-jwt-secret-change-me-32chars`.
   - `main.py:36-42` sets `allow_origins=["*"]` with `allow_credentials=True`.
7. **`init_db()` uses `create_all` while SQL migrations exist:** **CONFIRMED.** `database.py:53-56` runs `Base.metadata.create_all` at startup (`main.py:24`). Neither `alembic.ini` nor an `alembic/` env exists in `backend/` despite `alembic` being listed in `pyproject.toml:17` and raw SQL files `0001_initial.sql`, `0002_nav_kb.sql` existing. High schema-drift risk in production.
8. **`canTakeScreenshot` and `flagRequestEnhancedWebAccessibility` declared unused:** **CONFIRMED.** Both appear in `saarthi_accessibility.xml:5,7` (and `flagRequestEnhancedWebAccessibility` in `SaarthiAccessibilityService.kt:149`), and `Select-String` across `mobile/android/app/src` found **zero** calls to `takeScreenshot` or WebView accessibility handling. High Play Store accessibility review rejection risk.
9. **Release build signing, minify, network security config, cleartext:** **CONFIRMED.** `mobile/android/app/build.gradle.kts:25-29` signs `release` with `signingConfigs.getByName("debug")` and omits `isMinifyEnabled = true` / R8. No `network_security_config.xml` exists in `res/xml/`, and `AndroidManifest.xml` does not set `usesCleartextTraffic` (Android 9+ blocks `http://10.0.2.2:8000` / `http://localhost:8000` by default unless configured).
10. **Offline / mid-task network-drop failure mode:** **PARTIAL.** `SaarthiBackendApi._fallbackPlan` (`backend_api.dart:185-296`) provides 3 hardcoded offline plans (WhatsApp font, Wi-Fi, Display text) when initial `/events` fails, and `SaarthiAccessibilityService` can step through a loaded plan locally via `StepResolver` + `TtsSpeaker`. However, if network drops mid-task when `StepResolver` needs slow-path `recoverMissingTarget` (`SaarthiAccessibilityService.kt`), `recoverMissingTarget` returns `null` (`BackendClient.kt:114`) and `FallbackRecognizer` has no working L3 offline STT.
11. **Backend fallback paths that hide failures & alerting:** **CONFIRMED.**
    - `sessions.py:293-294` returns `_canned_response(body)` whenever `gemini_api_key == "ci-placeholder"`, and `_run_agent` falls back to `_canned_response` if `_GRAPH is None` (`sessions.py:150`) or `new_state.directive is None` (`sessions.py:187`).
    - `gemini.py:60-69` returns `None` on timeout or non-429 exceptions (`gemini_model` defaults to `"gemini-3.5-flash-lite"` in `config.py:27`, which will silently return `None` if invalid/deprecated!).
    - No metrics/Prometheus counter or alerting exists for fallback rate.
12. **Test quality (unmocked SDKs, no assertions, replay fixtures):** **PARTIAL.**
    - **Unmocked SDKs:** `test_intent.py:103-105` patches `google.generativeai.*` for `call_gemini_structured`, and `test_e2e_events.py:70-77` patches `call_gemini_structured`; however, `tests/api/test_api_p3.py` and `tests/agent/test_style_p10.py` fail collection if `python-jose` is missing, and `test_api_p3.py` mocks `mint_client_token`.
    - **No assertions:** All read test files (`test_schemas.py`, `test_log_lint.py`, `test_intent.py`, `test_agent_p8.py`, `VoicePipelineTest.kt`, `ScreenPerceptionTest.kt`, `GuidanceAndOverlayTest.kt`, `onboarding_test.dart`, `preferences_history_test.dart`) contain explicit assertions.
    - **Replay/inflated fixtures:** `eval/report.py:74-192` loops over the exact same fixture inputs (`range(10)`, `range(8)`, `range(5)`) to inflate `total_cases` to 59, and `tests/agent/test_e2e_events.py:54-67` feeds a hardcoded `mock_plan` copied directly from `font_size_v2.json`.
13. **Raw (unredacted) screen data reaching network or logs:** **PARTIAL.** `BackendClient.kt:71,98` enforces `RedactedSnapshot` at compile time, and `ScreenNormalizer.kt:89-92` fails closed (`return null`). However:
    - `Redactor.kt` does **not** redact WhatsApp `[contact]` / `[message]` rows yet, so raw chat contact names/messages inside `text`/`desc` can reach the backend.
    - `test_log_lint.py` only scans `backend/app/**/*.py` keyword arguments and string constants — it does **not** scan `mobile/android` or `mobile/lib`, nor positional format strings or exception strings in Python.

---

## 5. Docs-vs-Code Discrepancy Table (`eval/p1_checklist.md`)

| ID | Case | Checklist Claim | Verdict | Evidence & Reason |
|---|---|---|---|---|
| A8 | Empty / filler transcript | Verified in `intent_node` | **Partially** | `intent_node` (`intent.py:68-76`) handles empty string; `VoiceController` filler filter not wired |
| A10 | Tamil returned in 3 scripts | Verified in `test_intent.py` | **Partially** | `ControlGrammar.kt` has Tamil/romanized/EN; `test_intent.py` mocks Gemini so 3-script NLU is untested |
| A11 | Code-mix detected as one language | Verified in `test_intent.py` | **Confirmed** | `intent_node` ignores `detected_language` (`intent.py:65`) |
| A12 | Wispr socket fails to open | Implemented; pending mock WS | **Contradicted** | `WisprStreamer` only emits `WS_FAILURE`; `FallbackRecognizer` has **no** L2 REST implementation |
| A14 | Wispr token expired | Implemented | **Contradicted** | `TokenStore.kt:18-23` does not implement 80% refresh; `WisprStreamer.kt:71-74` never invokes `onRefreshToken` |
| A15 | Mic permission revoked | Implemented | **Partially** | `OnboardingScreen` requests mic, but `ChatScreen` mic button is a UI stub |
| B2 | Tamil TTS missing | Implemented; pending device | **Contradicted** | `OnboardingScreen` has **no** TTS language check step (`onboarding_screen.dart:19-106`) |
| C1 | A11y service disabled/killed | Verified in `preferences_history_test.dart` | **Confirmed** | `HomeScreen(accessibilityEnabled: false)` renders re-enable card (`home_screen.dart:123-169`) |
| C4 | Duplicate labels | Implemented | **Confirmed** | `StepResolver.kt:49-54` returns `AMBIGUOUS` on close tie |
| C5 | Event storm | Implemented | **Confirmed** | `EventDebouncer.kt` + `ScreenSignature.kt` implemented & unit-tested |
| C7 | Target below fold | Schema & fixture verified | **Confirmed** | `ScrollHintDirective` schema & `scroll_hint.json` round-trip pass |
| C14 | Stale element ID | Verified in `test_agent_p8.py` | **Confirmed** | `SessionCoordinator.acceptDirective` + `resolve.py` reject unknown/stale IDs |
| C15 | Very large snapshot | Implemented | **Partially** | `MAX_ELEMENTS = 60` & `truncated` exist, but uses tree-order `take(60)` without prioritization |
| D2 | Card covers target | Implemented | **Confirmed** | `CardPlacement.kt` avoids `target + padding` |
| E1, E2, E4, E11, F9, H2, H3, H4, H9, I2, I3, I5, I6, J1, J2, J3, J5, J7 | Backend agent & API cases | Verified in `test_agent_p8.py` / `test_intent.py` / `test_api_p3.py` / `test_style_p10.py` | **Partially** | Logic exists and unit tests mock Gemini/Wispr, but `test_api_p3.py` & `test_style_p10.py` fail collection without `python-jose`, and async tests hung in sandbox |
| E12 | Says "stop" | Implemented | **Partially** | `ControlGrammar.Command.STOP` exists, but `VoiceController` is not wired to `SessionCoordinator` |
| E15 | "Do it for me" | Implemented | **Confirmed** | `SessionCoordinator.ALLOWED_ASSIST_ACTIONS` restricts to `OPEN_APP` + `localYesConfirmed` |
| F1, F2 | Incoming call / Screen off | Implemented | **Contradicted** | `State.PAUSED` exists in `SessionCoordinator.kt:14`, but **no** `BroadcastReceiver` for `PHONE_STATE` or `ACTION_SCREEN_OFF` exists |
| G1 | Restricted settings | Implemented; pending device | **Contradicted** | `OnboardingScreen` step 2 (`onboarding_screen.dart:47-60`) has no Android 13+ restricted-settings walkthrough |
| G2 | OEM battery killer | Implemented; pending device | **Contradicted** | `OnboardingScreen` (`onboarding_screen.dart:19-106`) has **no** battery optimization or OEM autostart step |
| H6 | Wispr outage | Implemented | **Contradicted** | `FallbackRecognizer.kt` is a state counter only — L3 Android `SpeechRecognizer` is not implemented |
| I1 | Password field | Implemented | **Confirmed** | `ScreenNormalizer.kt:49-53` hides `text`/`desc` when `isPassword` is true |
| I9 | Contact names / messages | Implemented | **Contradicted** | `Redactor.kt:14,19` lists `[contact]` / `[message]` in docstring only; no implementation exists |

---

## 6. Stubs, Canned Responses, TODOs, and Mocked-Out Tests

- **Canned responses:** `backend/app/api/v1/sessions.py:72-140,150-151,187-188,293-294` (`_canned_response` returned when `gemini_api_key == "ci-placeholder"`, `_GRAPH is None`, or `directive is None`).
- **Offline hardcoded plans:** `mobile/lib/core/backend_api.dart:185-296` (`_fallbackPlan` returns 3 hardcoded plans).
- **Stub / unimplemented components:**
  - `mobile/lib/features/conversation/chat_screen.dart:46,153-179` (`_listening` banner does not record audio).
  - `mobile/android/app/src/main/kotlin/ai/saarthi/voice/FallbackRecognizer.kt:7-34` (state counter only; no L2 REST / L3 `SpeechRecognizer`).
  - `mobile/android/app/src/main/kotlin/ai/saarthi/net/TokenStore.kt:12,18-23` ("Full implementation in P5"; 80% refresh missing).
  - `mobile/android/app/src/main/kotlin/ai/saarthi/screen/Redactor.kt:14,19` ("Full implementation in P7"; `[contact]` / `[message]` missing).
  - `backend/app/core/logging.py:9-24` (`_StubLogger` when `structlog` absent).
  - `backend/app/recipes/loader.py:28` ("embedding similarity in backlog").
- **CI hiding errors:** `.github/workflows/ci.yml:59` (`mypy app || true`).
- **Mocked-out / inflated tests:**
  - `backend/tests/agent/test_intent.py`, `test_agent_p8.py`, `test_e2e_events.py` (mock `call_gemini_structured`).
  - `backend/tests/api/test_api_p3.py` (mocks `mint_client_token` & `revoke_client_token`).
  - `backend/tests/agent/test_style_p10.py:88` (calls `check_and_enforce_usage_anomaly` directly because no endpoint calls it).
  - `eval/report.py:74-192` (repeats identical cases in `range(10)`, `range(8)`, `range(5)` loops).

---

## 7. Confidence and Limits

- **Could not run in this environment:**
  - `flutter analyze`, `flutter test`, `./gradlew testDebugUnitTest`, `./gradlew assembleRelease` (Flutter/Android SDKs not installed).
  - `mypy app` (`mypy` not installed) and `pip install` (`pypi.org` unreachable in offline sandbox; `python-jose` missing, blocking collection of 3 backend test files).
  - Any `@pytest.mark.asyncio` test or `eval/report.py` (Python `asyncio` event loop hangs in this Windows sandbox).
  - Any physical-device or live-API check (no Android device, no Wispr/Gemini API keys).
- **Score caps applied:** Per rubric, no feature is scored above **40% Verified** for mocked unit tests, and **all** device/live-dependent features are capped at **0–40% Verified**. Any feature lacking full P1 edge-case coverage is capped at **≤ 75% Code-Complete**.
