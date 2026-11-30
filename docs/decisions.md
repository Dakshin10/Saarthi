# Decision Record

Decisions are recorded here when a spike or check forces a choice that affects the architecture, protocol, or implementation.

## Template

**Date:** YYYY-MM-DD  
**Context:** Why was this decision needed?  
**Decision:** What was decided?  
**Consequence:** What does this change, enable, or risk?

---

## Decisions

### D1 — Reconcile P2 contract schema inconsistencies (03, 04, 06)

**Date:** 2026-11-28  
**Context:** Phase P2 identified four small mismatches between `03`, `04`, and `06`:
1. `StepSpec` in `04 §3` lacked `assist`, while `06 §2.4` included `assist: {type: OPEN_APP, package: ...}`.
2. `04 §1` stated `GUIDE_STEP` includes the remaining plan, while `06 §2.4` put `plan` on the response envelope of `CONFIRM_INTENT`.
3. `activity_hint` appeared in `03 §3.2` but not in `06 §2.4`.
4. `step_index` / `step_total` semantics were unspecified when `open_app` is step 1.

**Decision:**
1. Add optional `assist` (`{type: "OPEN_APP", package: string} | null`) to `StepSpec.json`.
2. Carry `plan` on the `EventResponse` envelope (`{event_seq, directive, plan}`) whenever the plan is created or updated, and include `plan_version` on `GUIDE_STEP` so the device detects version drift without resending the full plan every step.
3. Add optional `activity_hint: string | null` to `ScreenSnapshot.json`.
4. `step_index` is 1-based (`1..step_total`), and `step_total = len(plan.steps)` (so `open_app` counts as step 1 if included in `plan.steps`).

**Consequence:** Both Pydantic models (`backend/app/agent/schemas.py`) and Kotlin models (`ai.saarthi.net.model`) are generated from `docs/schemas/` with zero drift.

### D2 — Gemini model ID and prompt versioning (P6)

**Date:** 2026-11-28  
**Context:** Phase P6 requires locking the Flash-tier model ID and versioning the system prompt.  
**Decision:** Use `gemini-3.5-flash-lite` as the default configurable `GEMINI_MODEL` in `backend/app/core/config.py` for lowest cost and fastest slow-path latency (`< 2.0 s` p50 target), with `gemini-3.8-flash` available as a drop-in env override if complex planning needs higher reasoning capacity (temperature `0.1`, structured JSON output, `5.0 s` plan timeout, `3.0 s` resolve timeout, 1 retry on invalid JSON). System prompt is versioned in `backend/app/agent/prompts/system_v1.py` (`PROMPT_VERSION = "v1"`).  
**Consequence:** Easy to switch between `gemini-3.5-flash-lite` and `gemini-3.8-flash` via `GEMINI_MODEL` env var without code changes.

### D3 — Navigation Knowledge Base Phase 1 schema, pgvector dual-dialect storage, and path costing

**Date:** 2026-11-28  
**Context:** Guided Mode needs an extensible per-app navigation graph (screens as nodes, taps as edges, multilingual labelled destinations) keyed cleanly across app package, version range, OEM, and system language, while keeping `pytest` fast on SQLite in CI and using `pgvector` in Docker/Postgres.  
**Decision:**
1. Model `NavApp`, `NavElement` (`TargetSelector` with an ordered fallback list of `resource_id`, multilingual `text`, `content_desc`, `class_name`, `region_hint`, `index_among_siblings`), `NavScreen`, `NavEdge`, and `NavDestination` in `docs/schemas/Nav*.json`, regenerating both Pydantic v2 models (`backend/app/agent/schemas.py`) and Kotlin DTOs (`Models.kt`) from `scripts/gen_models.py`.
2. Enforce `(package, version_range, oem, system_lang)` uniqueness on `nav_apps` and propagate it across `nav_screens`, `nav_elements`, `nav_edges`, and `nav_destinations` in `backend/app/db/migrations/0002_nav_kb.sql` with `pgvector/pgvector:pg16` (`VECTOR(768)` + HNSW index) in `docker-compose.yml` and an `EmbeddingVector` SQLAlchemy `TypeDecorator` that stores `VECTOR(768)` on PostgreSQL and JSON float arrays on SQLite.
3. Preserve final terminal actions such as `Select Large` on `NavDestination.target_control` so graph edges handle navigation (`s1..s5`) and `dijkstra_path` appends `target_control` (`s6`) to reproduce `font_size_v2.json` 1:1.
4. Compute edge traversal cost as `1.0 + 1.0 / max(verified_count, 1) + 2.0 * fail_count`, skip `status="stale"` edges, and wrap Gemini embeddings (`models/text-embedding-004`) so 429s raise `GeminiRateLimitedError` with optional lexical fallback in `app/nav/search.py`.

**Consequence:** Both recipe-imported graphs and future Phase 2 crawled graphs share one schema/query layer, testable identically on SQLite and Postgres+pgvector without touching `plan.py` until Phase 3.

### D4 — Debug-only BFS Crawler, Signature Stability, Content-List Collapsing, and Double PII Guard (Phase 2)

**Date:** 2026-11-28  
**Context:** Crawling live Android Settings and WhatsApp requires strict build isolation, dynamic-text immunity in `ScreenSignature`, avoiding unsafe clicks/mutations, and separating repeated user-content lists from distinct Settings menu rows.  
**Decision:**
1. Keep all crawler classes and `CrawlBroadcastReceiver` strictly inside `mobile/android/app/src/debug/`; expose only a generic `FLAG_DEBUGGABLE`-gated event observer hook in `SaarthiAccessibilityService.kt` (`src/main`) so release builds strip all crawl logic cleanly.
2. Harden `ScreenSignature.compute` with `canonicalLabel(...)` to ignore dynamic view IDs (chat previews, unread counters, dates, battery/clock) and strip timestamps, percentages, relative times, and storage counts before SHA-256 hashing while keeping `Redactor.kt` output intact.
3. Collapse repeated user-content `RecyclerView`/`ListView` siblings (`conversations_list`, `contact_row`, `apps_list`, etc., or repeated rows with timestamps/PII) to index `0` (`structural_only=true`, scrubbed text), while preserving distinct Settings menu rows (`Display`, `Notifications`, `Chats`, `Wallpaper`) so BFS reaches every target setting screen without entering chat threads.
4. Apply a server-side PII guard in `backend/app/nav/ingest.py` (`detect_pii_reason`) rejecting phone numbers, emails, UPI IDs, cards, chat messages, and non-UI Title Case personal names on ingestion before Gemini breadcrumb/description labelling (`lint_speech_text` <= 15 words, `needs_review=True`).

**Consequence:** Safe debug-only graph collection on emulators/test accounts with double client+server PII filtering and verified release exclusion.

### D5 — Navigation KB Phase 3 LangGraph planner integration, OEM fallback, and Flutter client routing

**Date:** 2026-11-29  
**Context:** Phase 3 connects the Navigation KB (`search_destinations` + Dijkstra `load_app_graph`/`dijkstra_path`) directly into the LangGraph runtime (`plan_node`) so planned tasks resolve deterministically from stored graphs before invoking Gemini, while supporting device OEM preferences, live mid-screen replanning, and expanded offline WhatsApp recipes.  
**Decision:**
1. Extend `SessionState` with `oem`, `device_model`, and `nav_destination_id`, populated before graph execution in `backend/app/api/v1/sessions.py` from `Install.device_model` (`infer_oem_from_device_model`) and `Preference.language` (with optional `ui_locale` mapping on `POST /v1/sessions`).
2. Run `plan_from_nav_kb` first inside `plan_node` (`backend/app/agent/nodes/plan.py`), skipping Gemini (`gemini_calls` unchanged) when a destination scores `>= 0.45` and Dijkstra yields a valid path from either the live `screen_signature` or the app entry screen; gracefully fall back to the existing recipe + Gemini path on unseeded DBs or low-confidence matches so existing H3 timeout/clarity guarantees remain intact.
3. Expand WhatsApp offline/KB coverage with `whatsapp.notifications.v1` (`wa.settings.notifications`) and `whatsapp.wallpaper.v1` (`wa.settings.chats.wallpaper`), update `nav_path_to_plan` to generate strict single-language (`en`/`ta`/`hi`/`ta_mixed`) `<= 15`-word steps via `lint_speech_text`, and update `SaarthiBackendApi` (`mobile/lib/core/backend_api.dart`) to forward locale and sync both KB plans and notifications/wallpaper fallback plans.

**Consequence:** Known WhatsApp and Android Settings tasks resolve in single-digit milliseconds with zero LLM planning calls, adapt to mid-task screen context and OEM differences with `"generic"` fallback, and work seamlessly offline in English, Tamil, and Hindi.



