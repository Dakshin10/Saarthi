# Saarthi AI — India-Region Deployment Guide (`asia-south1`, Mumbai)

This document describes the production deployment topology for Saarthi AI's cloud-first backend in **GCP `asia-south1` (Mumbai)** to minimize voice, screen-guidance, and WebSocket round-trip latency for users in India while keeping data resident in-region.

> **Note:** This repo contains deployment configs (`backend/Dockerfile`, `.env.prod.example`) ready for CI/CD. Do not run live deploys from developer laptops without approved GCP project credentials.

---

## 1. Architecture Topology (`asia-south1`)

- **Compute:** Cloud Run (or GKE Autopilot) running [backend/Dockerfile](file:///d:/Hachaton_projects/ScalerXwispr_Harrington/Saarthi/backend/Dockerfile) on port `8000` with session affinity / WebSocket support (`--timeout=3600` on Cloud Run so persistent `/v1/sessions/{id}/stream` sockets stay open).
- **Database:** Cloud SQL for PostgreSQL 16 with `pgvector` extension enabled (`CREATE EXTENSION IF NOT EXISTS vector;`) inside private VPC (`asia-south1`).
- **Session Store:** Memorystore for Redis (Standard tier HA in `asia-south1`) storing `SessionState` JSON under `saarthi:session:{session_id}` with sliding TTL (`SESSION_STATE_TTL_SECONDS=3600`). Sessions survive Cloud Run instance restarts and client reconnects.
- **Secrets:** Google Secret Manager (`WISPR_ORG_KEY`, `GEMINI_API_KEY`, `JWT_SECRET`, DB password) mounted as runtime env vars — never baked into Docker images or committed to Git.
- **Observability:** OpenTelemetry spans (`OTEL_ENABLED=true`, `OTEL_EXPORTER_OTLP_ENDPOINT`) exported to Cloud Trace / OTLP collector. Span attributes are strictly allowlisted (`backend/app/core/tracing.py`) so transcripts and screen text never appear in traces.

---

## 2. Database Migrations & Embedding Setup

Before routing traffic to a new release:

```bash
cd backend
alembic upgrade head
```

To re-embed `nav_destinations` after an embedding model or version change:

```bash
python scripts/reembed.py --batch-size 16
```

---

## 3. Container Build & Cloud Run Checklist

1. Copy `.env.prod.example` values into Secret Manager / Cloud Run env configuration.
2. Build container image for `linux/amd64`:
   ```bash
   docker build -t asia-south1-docker.pkg.dev/$PROJECT_ID/saarthi/backend:latest ./backend
   ```
3. Configure Cloud Run service in `asia-south1`:
   - VPC Connector attached for private access to Cloud SQL + Memorystore Redis.
   - WebSockets enabled (`request timeout = 3600s`, HTTP/1.1 + WebSocket upgrade).
   - Health check path: `/v1/health`.
   - Minimum instances `>= 1` in production to eliminate cold-start latency on voice sessions.
