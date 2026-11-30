# Saarthi — App Navigation Guide & Implementation Plan

> Voice-first Android navigation companion that understands other apps' screens and features via an **offline state-machine App Map + live Accessibility & opt-in Vision** and guides users step-by-step **without ever acting autonomously on third-party apps**.

This file tracks the architecture rules, immediate live-device bug fixes (**Phase 0**), and the **6 core build phases (Phases 1–6)** for the feature-extraction and on-screen guidance system.

---

## 0. Architecture Principles, Policy Constraints & Working Rules

### Dual-Layer App Understanding
1. **Layer 1 — Pre-Built App State Machine (Offline Map):**
   - Inspired by *Agent-SAMA* (AAAI 2026), each mapped `(package_name, version_code)` is modeled as a state machine (`Screen` states + `Transition` actions + multilingual `Feature` targets with optional `deep_link`).
   - Finding a feature becomes a fast, deterministic weighted BFS lookup rather than zero-shot trial-and-error.
2. **Layer 2 — Live Accessibility Tree + Opt-In Vision Fallback:**
   - Android `AccessibilityService` extracts the live UI tree; `AccessibilityService.takeScreenshot()` (API 30+, respecting `FLAG_SECURE`) pairs with a `VisionClient` when controls are unlabeled or screens are unknown, queueing unknown screen fingerprints for offline crawling.

### Non-Negotiable Hard Constraints (Google Play Jan 2026 Accessibility Policy)
| # | Constraint | Enforcement |
|---|---|---|
| C1 | **GUIDE MODE ONLY** | Never call `performAction()` for navigation or `dispatchGesture()` on third-party apps. Highlight via `TYPE_ACCESSIBILITY_OVERLAY`; user performs every tap. |
| C2 | **Prominent Disclosure + Affirmative Consent** | Explicit tap-to-accept disclosure screen before enabling AccessibilityService (what is read, why, what leaves the device). |
| C3 | **Skip Password Fields** | Skip `node.isPassword == true` completely during tree extraction. |
| C4 | **On-Device PII Redaction** | Tested module redacts OTPs, phone numbers, account/card numbers, UPI IDs, amounts, and emails before any payload leaves the device. |
| C5 | **Respect `FLAG_SECURE`** | If `takeScreenshot()` returns blank/black or `ERROR_TAKE_SCREENSHOT_SECURE_WINDOW`, do not retry or bypass; fall back to tree + offline map. |
| C6 | **Opt-In Usage Feedback (No Screen Text)** | Store only screen fingerprint hashes and element IDs in tap sequences under a separate opt-in (`consent_trace=true`). |
| C7 | **Allowlisted Static APK Analysis** | Static APK analysis runs strictly on APKs listed in a config allowlist (starting with our `sample-app`). |
| C8 | **Future-Proof Shortcuts (`AppFunctions` / Deep Links)** | Offer `"Open directly"` via extracted deep links / Settings panels, and keep an adapter ready for Android 16+ `AppFunctions` (`EXECUTE_APP_FUNCTIONS`). |

### Multi-Source Comparison & Fusion Rules

| Method | Gives you | Misses / risk |
|---|---|---|
| Accessibility tree | Exact buttons, text, resource IDs, clickable flags, positions. Fast and cheap. | Icon-only buttons with no label; Flutter, game, and WebView screens can be sparse |
| Screenshot + vision model | Reads icons, images, and visual layout the tree can't describe | Slower and costlier; banking/UPI apps often block screenshots (they come back black) |
| Static APK analysis | Full list of screens (activities), deep links, and `strings.xml` in every language the app ships | No runtime flow; check each app's terms before decompiling |
| Automated crawler (emulator) | The navigation graph: which tap leads to which screen | Can't get past logins or OTP screens without test accounts |
| Web / help docs | What features exist and their official names ("How to block a UPI ID") | Often outdated compared to the current app version |
| Usage feedback | Confirms which paths actually work for real users | Only with consent; store tap sequences, never screen text |

- **Core Data Model (Pydantic + PostgreSQL JSONB + Kotlin Data Classes):**
  - `AppVersion(package_name, version_code, version_name, analyzed_at)`
  - `Screen(screen_id, package_name, version_code, activity_name, resource_id_set, title_text, sources[], confidence)`
  - `Element(element_id, screen_id, resource_id, text, content_desc, vision_label, class_name, clickable, bounds_norm, sources[], confidence)`
  - `Transition(from_screen_id, element_id, to_screen_id, observed_count, sources[])`
  - `Feature(feature_id, package_name, name, aliases[], description, target_screen_id, deep_link, sources[])`
  - `Sources`: `STATIC_APK`, `CRAWLER`, `DOCS`, `A11Y_TREE`, `VISION`, `USAGE`
- **Screen Fingerprinting (Python + Kotlin Parity):**
  - `fingerprint = sha256(package_name + "|" + activity_name + "|" + sorted stable resource IDs)`
  - Ignore resource IDs inside `RecyclerView`/list items; if `< 3` stable resource IDs exist, include normalized text of the top 3 largest non-editable text nodes.
  - Runtime match: exact hash first, else Jaccard similarity on `resource_id_set >= 0.8` within same `(package_name, version_code)`.
- **Fusion & Confidence Math:**
  - Match elements across sources by `resource_id` -> bounds overlap (`IoU >= 0.6`) -> normalized text; merge `vision_label` onto unlabeled clickable nodes.
  - Confidence starts at `0.0`: `+0.4` `A11Y_TREE`/`CRAWLER`, `+0.3` `STATIC_APK`, `+0.2` `VISION`, `+0.1` `DOCS`, `+0.1` per 10 `USAGE` confirmations (cap `1.0`); configurable weights.
  - Keyed by `(package_name, version_code)`; on version bump, copy previous map with confidence halved and queue a re-crawl.

### Working Rules (Every Phase)
1. Work through phases in order.
2. At the end of each phase: run all tests (`pytest`, `ruff`, `mypy --strict`, `./gradlew testDebugUnitTest`, `flutter test`, `flutter analyze`), add unit tests for all new logic, verify zero secrets and zero PII in logs, update `docs/ARCHITECTURE.md`, summarize what was built + assumptions, and **stop for review** before starting the next phase.
3. Ask before adding any new dependency not listed in the stack.

---

## 1. Phase Overview & Status

| Phase | Name | Goal | Status |
|---|---|---|---|
| **P0** | Immediate Live Device Fixes | Fix installed-app truncation, KB auto-seed, Groq fallback, WS `seq`, false-positive hold & live step progression from `sess_048026185cc44f34` | ☑ |
| **P1** | Data Model + Fingerprinting + Fusion | Backend Pydantic/PG models, cross-language fingerprint vectors, fusion rules, weighted BFS | ☐ |
| **P2** | Android Accessibility + Extraction + Redaction | Consent screen, `node.isPassword` skip, tested PII redactor, Kotlin fingerprint parity, local debug inspector | ☐ |
| **P3** | Offline Pipeline | Allowlisted static APK analyzer (`androguard`) + `uiautomator2` BFS crawler on `sample-app` | ☐ |
| **P4** | Guide Overlay + Runtime Flow + Local Cache | `TYPE_ACCESSIBILITY_OVERLAY`, Room `(package, versionCode)` cache, BFS pathing, deep-link shortcut, event-driven loop | ☐ |
| **P5** | Vision + LLM Fallback + Voice | `LlmClient` / `VisionClient`, API 30+ `takeScreenshot()` + `FLAG_SECURE` fallback, STT/TTS (`en` + `hi` + `ta`) | ☐ |
| **P6** | Usage Feedback (Opt-In) | Consent-gated tap-sequence telemetry (fingerprint + element IDs only), batch upload, fusion confidence updates | ☐ |

---

## 2. Phase 0 — Immediate Live Device Hotfixes (From `sess_048026185cc44f34`)

- **0.1 Full Installed-App Context & Intent Guard (`backend/app/agent/nodes/intent.py`, `plan.py`):**
  - Pass up to 150 apps from `state.device_apps` (instead of `[:25]`), putting deterministically matched app labels first so Instagram (#64) and WhatsApp (#84) are never dropped.
  - Expand `_app_to_package` for common installed apps (`instagram`, `spotify`, `telegram`, `threads`, `flipkart`, `swiggy`, `zomato`, `uber`, `rapido`, `linkedin`, `x`).
  - Prevent LLM misclassification (`unsupported_sensitive` / `out_of_scope`) whenever `is_refused_intent(transcript)` is `False` and an installed app or actionable phrasing is present.
- **0.2 Auto-Seed Docker Postgres KB & Fix Groq Schema Fallback (`backend/app/main.py`, `groq.py`, `plan.py`, `grounded_plan.py`):**
  - Auto-run `seed_default_nav_kb` + `import_kb_seed_v1("saarthi_kb_seed_v1.json")` on startup (`app_env != "test"`) when `nav_destinations` is empty.
  - Inject compact JSON schema instructions into `system_content` when `GroqLLMClient.structured` falls back from strict `json_schema` (HTTP 400) to `json_object`.
  - Fall back to deterministic YAML recipe `Plan` construction if structured LLM output fails, and ensure `fetch_grounded_high_level_plan` outputs 4–6 concrete button-level steps starting with `Open <App>`.
- **0.3 Flutter App Labels & Clean Directive Cards (`mobile/lib/core/backend_api.dart`, `sessions.py`):**
  - Resolve `_displayNameForPackage` via `_installedApps` first (`com.instagram.android` -> `"Instagram"`, never `"android"`).
  - Do not emit `app_package` or render synthetic `"1. Open ... [Start Guidance]"` cards on `ASK`, `HOLD`, or refusal `SPEAK` directives.
- **0.4 Live In-App Step Progression (`SessionStreamClient.kt`, `sessions.py`, `SensitiveScreenDetector.kt`, `SaarthiAccessibilityService.kt`):**
  - Seed `SessionStreamClient.seqCounter` from `eventSeq` and track WS `seq` cleanly in `sessions.py` so snapshots aren't dropped after HTTP chat turns.
  - Remove Tamil `"பின்"` ("Back") false positive and restrict passive `sensitive_keyword` text triggers in `SensitiveScreenDetector.kt`; reset `state.is_sensitive` cleanly on new utterances/non-sensitive screens.
  - Bypass `PlanAheadExecutor` when `liveAgentMode == true` and apply incoming `GuideStepDirective` target rects/captions/speech continuously until completion.

**Exit Gate P0:** Replay all 3 failing phone queries against Docker backend with 100% step plans + verify live in-app overlay progression on device + `pytest`, `ruff`, `mypy --strict`, `flutter test`, `flutter analyze`, `./gradlew testDebugUnitTest` green.

---

## 3. Phase 1 — Data Model + Fingerprinting + Fusion (Backend Only)

- **Tasks:**
  - Define `AppVersion`, `Screen`, `Element`, `Transition`, `Feature`, and `Sources` Pydantic schemas and PostgreSQL tables (JSONB map storage, Alembic migration).
  - Implement shared screen fingerprinting (`sha256(package_name|activity_name|sorted_stable_resource_ids)`, ignoring `RecyclerView`/list items, `< 3` resource ID top-3 text fallback, Jaccard `>= 0.8`) and export `backend/tests/fixtures/fingerprint_vectors.json`.
  - Implement configurable fusion (`resource_id` -> `IoU >= 0.6` -> normalized text; `vision_label` filling; `+0.4` tree/crawler, `+0.3` static, `+0.2` vision, `+0.1` docs, `+0.1/10` usage capped at `1.0`; `0.5x` decay + re-crawl queue on new `version_code`).
  - Implement weighted BFS (`1 - confidence`) shortest path over `Transitions`.
- **Exit Gate P1:** Tests pass for fingerprint stability with varying list data, element fusion merging tree + vision labels, confidence math + version decay, and shortest weighted BFS path; `docs/ARCHITECTURE.md` updated.

---

## 4. Phase 2 — Android Accessibility Service + Extraction (No LLM Yet)

- **Tasks:**
  - Wire prominent disclosure + affirmative consent gate before AccessibilityService activation.
  - Implement `SaarthiAccessibilityService` + `ScreenNormalizer` extraction strictly skipping `node.isPassword` and never calling `performAction`/`dispatchGesture` on other apps.
  - Build tested `PiiRedactor` (OTPs, phone numbers, account/card numbers, UPI IDs, amounts, emails).
  - Implement Kotlin `ScreenFingerprint` matching all Python `fingerprint_vectors.json` vectors.
  - Add a Jetpack Compose local debug screen displaying extracted elements and fingerprints for the foreground app.
- **Exit Gate P2:** `PiiRedactor` tests, `node.isPassword` exclusion tests, Kotlin/Python fingerprint parity tests, and log-lint PII scan pass; `docs/ARCHITECTURE.md` updated.

---

## 5. Phase 3 — Offline Pipeline

- **Tasks:**
  - Implement config-allowlisted static APK analyzer using `androguard` (activities, intent filters, deep links, multilingual `strings.xml` -> `Feature.aliases[]`), starting with `sample-app`.
  - Implement `uiautomator2` emulator BFS crawler with max depth/time caps, back-navigation, and configurable destructive-button denylist (`delete`, `pay`, `send`, `logout`) writing `Screen`/`Element`/`Transition` rows.
  - Run end-to-end offline pipeline on `sample-app` and generate its fused feature map.
- **Exit Gate P3:** Allowlist security test, static APK parser test, crawler safety/denylist test, and end-to-end `sample-app` map generation pass; `docs/ARCHITECTURE.md` updated.

---

## 6. Phase 4 — Guide Overlay + Runtime Flow + Local Map Cache

- **Tasks:**
  - Render overlay strictly via `TYPE_ACCESSIBILITY_OVERLAY` (rounded rect + directional arrow + instruction + dismiss/`"stop"` control; no `SYSTEM_ALERT_WINDOW`).
  - Implement Room local map cache keyed by `(package_name, version_code)` + backend map sync.
  - Wire runtime loop: alias/intent feature resolution -> screen fingerprint / Jaccard lookup -> `"Open directly"` deep-link offer if available -> weighted BFS path -> event-driven `TYPE_WINDOW_STATE_CHANGED` / `TYPE_WINDOW_CONTENT_CHANGED` advance/re-plan.
- **Exit Gate P4:** Runtime pathfinding client, Room cache per version, deep-link shortcut, and event advance/re-plan unit tests pass; `docs/ARCHITECTURE.md` updated.

---

## 7. Phase 5 — Vision + LLM Fallback + Voice Interfaces

- **Tasks:**
  - Formalize `LlmClient` and `VisionClient` provider interfaces (secrets from env only).
  - Add API 30+ `AccessibilityService.takeScreenshot()` gated by opt-in toggle and `FLAG_SECURE` zero-retry fallback to tree + offline map.
  - Wire fallback endpoint for unknown screens (queues unknown fingerprint for crawl) and unlabeled icon resolution.
  - Wire `SpeechToText` and `TextToSpeech` interfaces with config-driven localized strings starting with English (`en`) and Hindi (`hi`) (plus Tamil `ta`/`ta_mixed`).
- **Exit Gate P5:** `FLAG_SECURE` zero-retry test, vision unlabeled-element test, unknown-screen logging/fallback test, and STT/TTS tests pass; `docs/ARCHITECTURE.md` updated.

---

## 8. Phase 6 — Usage Feedback (Opt-In)

- **Tasks:**
  - Implement opt-in `UsageFeedbackRecorder` capturing strictly `(from_screen_id, element_id, to_screen_id)` tap sequences (zero screen text) and uploading in batches.
  - Add backend ingestion endpoint feeding `fusion` (`observed_count++`, `+0.1` per 10 confirmations, capped at `1.0`).
- **Exit Gate P6:** Privacy rejection tests (any text field fails), opt-out zero-write test, fusion confidence increment test, log-lint PII scan, and `docs/ARCHITECTURE.md` update pass.
