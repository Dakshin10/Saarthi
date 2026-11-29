# Saarthi AI — Monorepo

> Voice-first Android companion: listens in English, Tamil, Hindi, and code-mixed speech, reads the live accessibility tree, highlights the exact control, and guides the user one verified step at a time.

## Repository layout

```
saarthi/
├── mobile/              Flutter app + Kotlin native core
│   ├── lib/             Flutter/Dart (UI, onboarding, home, chat, preferences, history, generated offline recipes)
│   ├── pigeons/         Pigeon bridge contract (saarthi.dart; MethodChannel bridge in SaarthiBridge)
│   └── android/app/src/main/kotlin/ai/saarthi/
│       ├── accessibility/   SaarthiAccessibilityService, EventDebouncer
│       ├── screen/          ScreenNormalizer, ScreenSignature, Redactor, PerceptionStrategy
│       ├── resolve/         StepResolver, PostconditionEvaluator
│       ├── overlay/         OverlayManager, StepCardView, MicBubbleView, CardPlacement, FloatingOverlayService
│       ├── circle/          CircleSession, CircleSelectionView, ScamFeatureExtractor (accessibility-text-only)
│       ├── task/            AssetTaskRepository (generated from backend/app/recipes/)
│       ├── voice/           VoiceController, VoiceTurnRouter, Vad, Packetizer, WisprStreamer, FallbackRecognizer, TtsSpeaker, ControlGrammar
│       ├── session/         SessionCoordinator
│       ├── net/             BackendClient, TokenStore, model/Models.kt
│       └── bridge/          SaarthiHostApiImpl
├── backend/             Python 3.12+ / FastAPI / LangGraph
│   ├── app/
│   │   ├── api/v1/      Endpoints: devices, voice, sessions, preferences, health
│   │   ├── agent/       LangGraph graph, nodes, prompts, state, schemas
│   │   ├── nav/         Navigation KB (importer, crawl ingest + PII guard, labeller, search, Dijkstra)
│   │   ├── integrations/ Wispr, Gemini
│   │   ├── safety/      Policy and risk tier computation (EN/HI/TA + BLOCKED tier)
│   │   ├── recipes/     Single source of truth JSON task recipes
│   │   └── db/          SQLAlchemy models + SQL migrations
│   └── tests/           API, agent, contract, Nav KB, recipe-drift, and log-lint tests
├── eval/                Offline agent eval harness (`report.py`), speech eval, P1 checklist
├── docs/                JSON Schemas (`docs/schemas/`) and decision log (`docs/decisions.md`)
├── saarthi-docs/        Engineering specification (`01`–`08`)
├── spikes/              Day-0 risk spike results (`spikes/RESULTS.md`)
├── scripts/             `check_secrets.py`, `gen_models.py`, `generate_offline_recipes.py`, Nav KB CLI tools, `demo_reset.sh`
└── docker-compose.yml   Postgres + backend for local dev
```

---

## Latest Features & Architecture Highlights

- **Voice Pipeline (Wispr Flow Primary + Explicit Android Speech Fallback):**
  - Wispr Flow remains the mandatory default STT provider (`/v1/voice/token` mints scoped tokens with `ta`/`en`/`hi` language support and daily usage caps; `VoiceController`, `VoiceTurnRouter`, and `WisprStreamer` handle pre-minting, 80% token refresh, 401/WebSocket retries, and floating-overlay mic capture).
  - If Wispr Flow fails, times out, or cannot connect, the chat and overlay surface explicit choices — **Try Android voice input**, **Retry Wispr Flow**, or **Type instead** — with a clear notice before using Android's native `SpeechRecognizer` (`FallbackRecognizer`). Providers are never switched silently, and `stt_provider` (`wispr` / `android_speech`) is tracked cleanly in session events and logs without logging raw transcripts or audio.
- **Agent, State & Offline Recipe Reliability:**
  - `resolve_node` handles `USER_IDLE` and `CONTROL` commands (`YES`/`NO`/`STOP`/`DONE`/`REPEAT`/`SLOWER`/`LOUDER`/`HELP`) cleanly even without a screen snapshot, while `verify_node` clamps step indices safely and completes cleanly on final-step postconditions.
  - Per-turn checkpoint updates reset stale `control_command` and cleared `sensitive_reason` state in `sessions.py`, and `find_recipe` matches multi-word recipe phrases in addition to single tokens.
  - `scripts/generate_offline_recipes.py` generates synchronized offline recipe data for Flutter (`offline_recipes.g.dart`) and Android assets (`AssetTaskRepository`); unknown offline queries prompt cleanly instead of defaulting to an unrelated guide.
- **Navigation Knowledge Base & Privacy-First Perception (`S3` / `S7`):**
  - `backend/app/nav/` supports idempotent recipe imports, multi-app crawl ingestion with server-side PII filtering, multilingual labeller output preserving terminal control metadata, and Dijkstra path-finding.
  - `SaarthiAccessibilityService` runs with `canTakeScreenshot="false"`, `hintText` + `TYPE_SYSTEM` window fallback, default-deny WhatsApp chat-row redaction, and accessibility-text-only `CircleSession` / `CircleSelectionView` / `PerceptionStrategy` / `ScamFeatureExtractor`.

---

## Feature Status (Code vs Verification)

- **Implemented & locally verified:**
  - **Flutter mobile:** UI flows (`OnboardingScreen`, `HomeScreen`, `ChatScreen`, `PreferencesScreen`, `HistoryScreen`), `SaarthiBridge` floating-bubble routing, Wispr failure choices & explicit Android fallback UI/provider tracking (`flutter analyze` → `No issues found!`; `flutter test` → `15` passed).
  - **Backend & recipes:** Syntax compilation (`compileall`), lint (`ruff check .`), static typing (`pyright app tests` → `0` errors with missing-`jose` warnings noted below), secret scan (`scripts/check_secrets.py`), and `27` synchronous `pytest` tests (schemas, recipe drift, log-lint, `find_recipe`, `CONTROL`/`USER_IDLE` handling, safety policy, postconditions, migration/Dijkstra).
- **Implemented, Android Gradle/device unverified (`DONE-UNVERIFIED`):** Turn-numbered `VoiceTurnRouter` + `VoiceController` + `FloatingOverlayService` mic FGS wiring, `WisprStreamer` retry/refresh + `FallbackRecognizer` opt-in flow, `S3` perception/overlay fixes, `PerceptionStrategy`, and `S7` accessibility-text-only Circle-to-Understand + `ScamFeatureExtractor`.
- **Partial / Planned:** Physical device E2E validation (`spikes/RESULTS.md` spikes `S1`–`S6` are `PENDING`), Alembic migration wiring (`alembic.ini` absent; `init_db()` uses `create_all`), release keystore signing + R8 minify, and `S8` versioned JSONL eval datasets.

---

## Commands to Run

### 1. Environment Setup

```bash
cp .env.example .env
# Fill in WISPR_ORG_KEY, GEMINI_API_KEY, and JWT_SECRET in .env
```

For Android builds, create `mobile/android/local.properties` (gitignored) with your local SDK paths:
```properties
sdk.dir=<path-to-android-sdk>
flutter.sdk=<path-to-flutter-sdk>
```

### 2. Backend — Local Server & Checks

```bash
# Docker Compose (Postgres + FastAPI)
docker compose up -d
curl -f http://localhost:8000/v1/health

# Direct FastAPI server (from backend/)
cd backend
python -m uvicorn app.main:app --host 0.0.0.0 --port 8000 --reload

# Lint & tests
python -m ruff check .
python -m pytest -v --tb=short
```

### 3. Recipe Sync & Security Checks

```bash
# Regenerate Android asset recipes & Dart offline recipes from backend/app/recipes/
python scripts/generate_offline_recipes.py

# Scan repository for leaked API keys (Invariant G1)
python scripts/check_secrets.py
```

### 4. Mobile — Flutter & Android Kotlin

```bash
cd mobile
flutter pub get
flutter analyze
flutter test

cd android
./gradlew testDebugUnitTest
```

### Known Environment Limitations
- **Android Gradle in this environment:** Requires `mobile/android/local.properties` (`sdk.dir` + `flutter.sdk`), a working JDK (`JAVA_HOME` pointing to Android Studio JBR; avoid the Oracle `javapath` shim in sandboxed shells), and network access to `dl.google.com` without TLS `AEADBadTagException` interception (`:app:checkDebugAarMetadata` fails offline without cached `androidx.preference:preference:1.2.1`).
- **Backend tests in this Windows environment:** Tests importing `app.core.auth` require `python-jose` installed, and `@pytest.mark.asyncio` tests hang in the Windows sandbox.

---

## Privacy & Safety Invariants

| # | Invariant |
|---|---|
| G1 | No Wispr or Gemini key in APK or repo (`scripts/check_secrets.py`) |
| G2 | Audio never touches our backend |
| G3 | `BackendClient` only accepts `RedactedSnapshot` (compile-time) and sends `SENSITIVE` with zero elements when `isSensitive == true` |
| G4 | No transcripts, screen text, or contact names in logs (`tests/test_log_lint.py`) |
| G5 | Every directive references only element IDs in its snapshot |
| G6 | Guided mode only; `OPEN_APP` requires local YES and user-named/authorized package |
| S7 | Circle-to-Understand scam analysis is explicitly user-initiated, accessibility-text-only (zero screenshots), blocked on banking/UPI packages and password fields, and sends only weighted `ScamSignals` + redacted text |
