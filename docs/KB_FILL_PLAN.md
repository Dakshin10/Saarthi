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
- Freshness engine & stale fallback: `backend/app/nav/freshness.py`, `backend/app/nav/planner.py`, `backend/app/api/v1/sessions.py`
- Nightly schedule & tests: `.github/workflows/kb_freshness.yml`, `backend/tests/nav/test_kb_freshness.py`
