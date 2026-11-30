# Device-Farm Crawling & Trace Promotion

## 1. Debug BFS Crawler (`ScreenCrawler`)
`mobile/android/app/src/debug/kotlin/ai/saarthi/crawl/ScreenCrawler.kt` runs a breadth-first crawl of target Android apps in debug builds only. It records redacted `NavScreen` nodes and `NavEdge` transitions without capturing user PII.

### Running on a Connected Device / Emulator
```powershell
./scripts/crawl_device_farm.ps1 -PackageName com.whatsapp -OutputJson crawl_output.json
```

### Ingesting into Layer 1 Knowledge Base
1. Export the redacted graph JSON from the debug build.
2. Ingest into PostgreSQL + pgvector via `backend/app/nav/ingest.py`.
3. Label new destinations with `backend/app/nav/labeller.py` and re-embed with `scripts/reembed.py` if needed.

## 2. Opt-In Trace Logging & Promotion (Layer 2 -> Layer 1)
- Users must explicitly opt in (`preferences.consent_trace = true`, default `false`).
- Every trace passes `assert_trace_pii_free` before storage in `trace_logs`.
- Run `python scripts/promote_traces.py --min-occurrences 3` to promote `N >= 3` identical successful paths into `needs_review = true` candidate destinations and `candidate` edges.
- Review and approve candidates via `GET /v1/nav/candidates` and `POST /v1/nav/candidates/{dest_id}/approve`.
- `record_edge_outcome` tracks `verified_count` and `fail_count`, marking edges `stale` after `K = 3` failures so `live_agent_node` takes over safely.
