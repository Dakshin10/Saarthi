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

