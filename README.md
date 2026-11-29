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
│   │   ├── integrations/ Wispr, Gemini
│   │   ├── safety/      Policy and risk tier computation (EN/HI/TA + BLOCKED tier)
│   │   ├── recipes/     Single source of truth JSON task recipes
│   │   └── db/          SQLAlchemy models + SQL migrations
│   └── tests/           API, agent, contract, recipe-drift, and log-lint tests
├── eval/                Offline agent eval harness (`report.py`), speech eval, P1 checklist
├── docs/                JSON Schemas (`docs/schemas/`) and decision log (`docs/decisions.md`)
├── saarthi-docs/        Engineering specification (`01`–`08`)
├── spikes/              Day-0 risk spike results (`spikes/RESULTS.md`)
├── scripts/             `check_secrets.py`, `gen_models.py`, `generate_offline_recipes.py`, `demo_reset.sh`
└── docker-compose.yml   Postgres + backend for local dev
```

---

## Feature Status (Code vs Verification)

- **Implemented & unit-tested (Flutter/Backend sync):** Flutter UI screens (`OnboardingScreen`, `HomeScreen`, `ChatScreen`, `PreferencesScreen`, `HistoryScreen`), generated offline recipes (`scripts/generate_offline_recipes.py` + `test_recipe_drift.py`), backend Pydantic contracts (`test_schemas.py`), log-linting (`test_log_lint.py`), and production canned-response guard (`sessions.py` + `/v1/health` `canned_fallback_count`).
- **Implemented, Android Gradle/device unverified (`DONE-UNVERIFIED`):** Turn-numbered `VoiceTurnRouter` + `VoiceController` + `FloatingOverlayService` mic FGS wiring, **Wispr Flow primary** token pre-mint / 80% refresh / 401 & WS retry recovery with explicit user-opt-in native Android `SpeechRecognizer` fallback (never auto-switched), `S3` perception/overlay fixes (`hintText`, `TYPE_SYSTEM` redaction, instant highlight clear + settled re-resolve, `scaledTouchSlop`), default-deny WhatsApp chat-row redaction, `SENSITIVE` empty-element fail-closed events, `PerceptionStrategy`, and `S7` accessibility-text-only Circle-to-Understand + on-device `ScamFeatureExtractor`.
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
- **Android Gradle in this environment:** Requires `mobile/android/local.properties` (`sdk.dir` + `flutter.sdk`), a working JDK (`JAVA_HOME` pointing to Android Studio JBR; avoid the Oracle `javapath` shim in sandboxed shells), and network access to `dl.google.com` without TLS `AEADBadTagException` interception to fetch AAR metadata.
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
