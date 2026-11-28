# Saarthi AI — Monorepo

> Voice-first Android companion: listens in Tamil / English / Tanglish, reads the current screen, highlights the exact control, and guides the user one verified step at a time.

## Repository layout

```
saarthi/
├── mobile/              Flutter app + Kotlin native core
│   ├── lib/             Flutter/Dart (UI, onboarding, home, preferences, history)
│   ├── pigeons/         Pigeon bridge contract (saarthi.dart)
│   └── android/app/src/main/kotlin/ai/saarthi/
│       ├── accessibility/   SaarthiAccessibilityService, EventDebouncer
│       ├── screen/          ScreenNormalizer, ScreenSignature, Redactor
│       ├── resolve/         StepResolver, PostconditionEvaluator
│       ├── overlay/         OverlayManager, HighlightView, StepCardView, MicBubbleView, CardPlacement
│       ├── voice/           VoiceController, Vad, Packetizer, WisprStreamer, FallbackRecognizer, TtsSpeaker, ControlGrammar
│       ├── session/         SessionCoordinator
│       ├── net/             BackendClient, TokenStore, model/Models.kt
│       └── bridge/          SaarthiHostApiImpl
├── backend/             Python 3.12+ / FastAPI / LangGraph
│   ├── app/
│   │   ├── api/v1/      Endpoints: devices, voice, sessions, preferences, health
│   │   ├── agent/       LangGraph graph, nodes, prompts, state, schemas
│   │   ├── integrations/ Wispr, Gemini
│   │   ├── safety/      Policy and risk tier computation
│   │   ├── recipes/     JSON task recipes (WhatsApp font size, Android display size)
│   │   ├── db/          SQLAlchemy models + SQL migrations
│   │   └── core/        Config, auth, errors, logging, rate limits
│   └── tests/           API, agent, contract, and log-lint tests
├── eval/                Offline agent eval harness (`report.py`), speech eval, P1 checklist
├── docs/                JSON Schemas (`docs/schemas/`) and decision log (`docs/decisions.md`)
├── saarthi-docs/        Engineering specification (`01`–`08`)
├── spikes/              Day-0 risk spike results (`spikes/RESULTS.md`)
├── scripts/             `check_secrets.py`, `check_secrets.sh`, `gen_models.py`, `demo_reset.sh`
└── docker-compose.yml   Postgres + backend for local dev
```

---

## Commands to Run

### 1. Environment Setup

```bash
cp .env.example .env
# Fill in WISPR_ORG_KEY, GEMINI_API_KEY, and JWT_SECRET in .env
```

### 2. Backend — Local Server (Docker Compose or Direct)

```bash
# Option A: Docker Compose (Postgres + FastAPI with hot reload)
docker compose up -d
curl -f http://localhost:8000/v1/health

# Option B: Run FastAPI directly (from backend/)
cd backend
python -m uvicorn app.main:app --host 0.0.0.0 --port 8000 --reload
```

### 3. Backend — Tests, Lint & Type Check

```bash
cd backend

# Lint
python -m ruff check .

# Type check
python -m mypy app

# Run all unit, API, contract, agent, and log-lint tests
python -m pytest -v --tb=short
```

### 4. Contracts & Codegen (JSON Schema → Pydantic + Kotlin)

```bash
# Regenerate backend/app/agent/schemas.py and mobile/.../Models.kt from docs/schemas/
python scripts/gen_models.py
```

### 5. Evaluation & Security Checks

```bash
# Run offline agent evaluation harness and regenerate eval/REPORT.md
python eval/report.py

# Run Wispr speech spike evaluation (after populating eval/speech/utterances.csv)
python eval/speech/run_wispr_eval.py --summary

# Scan repository (or built APK) for leaked API keys (Invariant G1)
python scripts/check_secrets.py
# Or on Linux/macOS:
bash scripts/check_secrets.sh
```

### 6. Mobile — Flutter & Android Kotlin

```bash
# Flutter dependencies, static analysis, and widget tests
cd mobile
flutter pub get
dart run pigeon --input pigeons/saarthi.dart
flutter analyze
flutter test

# Android Kotlin unit tests
cd mobile/android
./gradlew testDebugUnitTest

# Build & install debug APK on a connected physical phone
cd mobile
flutter build apk --debug
adb install -r build/app/outputs/flutter-apk/app-debug.apk

# Reset WhatsApp demo state on connected device
bash scripts/demo_reset.sh
```

---

## Implementation Phases

See [`implementation.md`](implementation.md) for the full 14-phase plan and exit gates.

## Privacy Invariants

| # | Invariant |
|---|---|
| G1 | No Wispr or Gemini key in APK or repo (`scripts/check_secrets.py`) |
| G2 | Audio never touches our backend |
| G3 | `BackendClient` only accepts `RedactedSnapshot` (compile-time) |
| G4 | No transcripts, screen text or contact names in logs (`tests/test_log_lint.py`) |
| G5 | Every directive references only element IDs in its snapshot |
| G6 | Guided mode only; `OPEN_APP` requires local YES |
