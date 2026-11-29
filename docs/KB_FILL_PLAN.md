# Saarthi Knowledge Base Fill Plan (Phases 1–7)

Branch: `saarthi-v3` (one clean commit per phase: `feat(kb-phaseN): ...`)

## Core Invariants
1. **Guide, don't act:** Saarthi overlay/app never performs UI taps for the user (only explicit `PROPOSE_ACTION` app/Settings launches after confirmation; host-side replay verifier lives strictly outside `mobile/` in `tools/kb_verify/`).
2. **Privacy & Redaction:** Only `RedactedSnapshot` / `ScreenDiff` leave the phone; `Redactor` strips phone/email/UPI/card/Aadhaar/IFSC; Teach Mode refuses sensitive screens and stores `user_types` with zero typed content.
3. **No Coordinates from LLM:** Every action binds to an existing clickable `element_id` or selector chain.
4. **Deny / Sensitive -> HOLD:** High-risk labels, banking/UPI/password/remote apps, and sensitive screens halt guidance in EN/TA/HI.
5. **No PII or Placeholders in KB:** `<placeholder>` tokens (`<contact row>`, `<photo>`, `<network name>`) become runtime role/region parameters and are never written as literal KB text.

---

## Phase-to-File Map

### Phase 1: Seed Importer, Fast Paths & Universal Fallbacks
- Seed asset & docs: `backend/app/recipes/seed/saarthi_kb_seed_v1.json`, `docs/KB_FILL_PLAN.md`
- Migration & models: `backend/app/db/alembic/versions/0006_kb_fill.py`, `backend/app/db/models.py`, `backend/app/db/database.py`, `backend/app/agent/schemas.py`
- Seed validator & importer: `backend/app/nav/seed_schema.py`, `backend/app/nav/seed_importer.py`, `scripts/import_seed.py`
- Seed isolation & universal fallbacks: `backend/app/nav/search.py`, `backend/app/nav/graph.py`, `backend/app/nav/fallbacks.py`, `backend/app/agent/nodes/plan.py`
- Android fast paths: `mobile/android/app/src/main/kotlin/ai/saarthi/device/DeviceContextProvider.kt`
- Tests: `backend/tests/nav/test_kb_seed_import.py`, `mobile/android/app/src/test/kotlin/ai/saarthi/device/FastPathTest.kt`

### Phase 2: OEM and Locale Awareness
- Android device context & resolver: `mobile/android/app/src/main/kotlin/ai/saarthi/device/DeviceContext.kt`, `DeviceContextProvider.kt`, `mobile/android/app/src/main/kotlin/ai/saarthi/resolve/StepResolver.kt`
- Session metadata wiring: `BackendClient.kt`, `SaarthiHostApiImpl.kt`, `saarthi_bridge.dart`, `backend_api.dart`, `backend/app/api/v1/sessions.py`, `backend/app/agent/state.py`
- Backend OEM/locale filtering: `backend/app/nav/planner.py`, `backend/app/nav/search.py`
- Tests: `mobile/android/app/src/test/kotlin/ai/saarthi/device/DeviceContextOemTest.kt`, `mobile/android/app/src/test/kotlin/ai/saarthi/resolve/StepResolverLocaleTest.kt`, `backend/tests/nav/test_kb_oem_locale.py`

### Phase 3: Teach Mode (Debug-Only Human Recorder)
- Android debug-only (`src/debug/`): `mobile/android/app/src/debug/kotlin/ai/saarthi/teach/TeachSessionModels.kt`, `TeachRecorder.kt`, `TeachBroadcastReceiver.kt`, `mobile/android/app/src/debug/AndroidManifest.xml`, `mobile/android/app/build.gradle.kts` (`verifyNoTeachModeInRelease`)
- Backend admin auth, merge & API: `backend/app/core/auth.py`, `backend/app/nav/teach_merge.py`, `backend/app/api/v1/nav_admin.py`
- Tests: `mobile/android/app/src/testDebug/kotlin/ai/saarthi/teach/TeachRecorderTest.kt`, `backend/tests/nav/test_kb_teach.py`

### Phase 4: Host-Side Replay Verifier
- Standalone verifier package: `tools/kb_verify/__init__.py`, `driver.py`, `runner.py`, `cli.py`, `dummy_fixtures.json`, `coverage_matrix.py`
- Backend verify-results endpoint: `backend/app/api/v1/nav_admin.py`
- Batch runner & matrix report: `scripts/verify_all.sh`, `scripts/verify_all.ps1`, `eval/kb_coverage.md`
- Tests: `backend/tests/nav/test_kb_verify.py`

### Phase 5: Review Queue, Strict Promotion Rules & Recipe Reconciliation
- Admin queue API & internal HTML review page: `backend/app/api/v1/nav_admin.py`, `backend/app/nav/promote.py`
- Recipe reconciliation: `backend/app/nav/reconcile.py`
- Tests: `backend/tests/nav/test_kb_review_promote.py`

### Phase 6: Localized Utterance Expansion & 5-Bucket Retrieval Eval
- Utterance generator (strictly no UI-label machine translation): `backend/app/nav/utterance_expand.py`
- Eval runner & report: `eval/kb_retrieval_eval.py`, `eval/kb_retrieval_report.json`
- Tests: `backend/tests/nav/test_kb_utterances_eval.py`

### Phase 7: Freshness, Consented Telemetry Decay & Weekly Digest
- Freshness engine & stale fallback: `backend/app/nav/freshness.py`, `backend/app/nav/search.py`, `backend/app/nav/planner.py`, `backend/app/api/v1/sessions.py`
- Nightly schedule & tests: `.github/workflows/kb_freshness.yml`, `backend/tests/nav/test_kb_freshness.py`

---

## Execution Status (Completed on `saarthi-v3`)
- **Phase 1 (`1544556`)**: Validated 35 tasks / 82 OEM variants from `saarthi_kb_seed_v1.json`, added `0006_kb_fill.py`, isolated `web_seed`/`seed` rows from Layer-1 Plan-Ahead, added API 29+ Settings panels + `ACTION_CAPTIONING_SETTINGS` + `ACTION_APP_NOTIFICATION_SETTINGS` fast paths, and added Settings-search / quick-tile universal hints.
- **Phase 2 (`3319a1e`)**: Added OEM/OS-skin/`uiLocale`/`osBuild`/app `versionCode` detection across Android/Dart/FastAPI, Unicode NFKC + Indic-safe normalization + bounded Levenshtein matching in `StepResolver.kt`, and OEM/locale KB lookup allowing cross-locale fallback only when every path edge is `locale_independent=True`.
- **Phase 3 (`484b36e`)**: Added debug-only Teach Mode (`src/debug/kotlin/ai/saarthi/teach/`) enforcing redaction, sensitive-screen halt, and zero typed content on `user_types`, guarded by Gradle `:app:verifyNoTeachModeInRelease`, plus admin JWT (`scope="admin"`) and `POST /v1/nav/teach`.
- **Phase 4 (`923af60`)**: Added host-side verifier `tools/kb_verify/` (`MockDeviceDriver` + `UiAutomator2Driver`), `scripts/verify_all.*`, `eval/kb_coverage.md` (`35/35` mock destinations across `82` seed rows), and admin-JWT `POST /v1/nav/verify-results`.
- **Phase 5 (`d0a4715`)**: Added 4-gate promotion enforcement (`check_promotion_gates`), admin review queue endpoints (`GET /v1/nav/candidates`, `PATCH`, `/split`, `/reject`, `/approve`, non-prod `GET /v1/nav/admin-ui`), and `reconcile.py` for legacy recipes.
- **Phase 6 (`cb46f8d`)**: Added deterministic 5-bucket utterance expansion (`utterance_expand.py`: >=10 synthetic phrasings/task/bucket, zero UI-label mutation, zero held-out leakage) and `eval/kb_retrieval_eval.py` (`eval/kb_retrieval_report.json`: 193 held-out queries, overall top-1 `0.8031`, top-3 `0.9119`).
- **Phase 7**: Added version staleness (`check_version_staleness`), consented field decay (`record_consented_field_outcome` gated on `consent_trace=True`, <0.70 over last-20 -> `needs_review=True` + `stale`), weekly freshness digest, `.github/workflows/kb_freshness.yml`, and `test_kb_freshness.py`.
