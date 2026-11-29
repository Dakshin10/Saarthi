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
  - No `alembic` configuration exists yet under `backend/` -> **Phase 1**.
  - `mobile/lib/core/backend_api.dart` had pre-existing formatting-only diff left out of Phase 0 changes.
