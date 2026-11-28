# 06 — API Contracts and Data

Agree on these contracts on Day 1 so mobile and backend can build in parallel. Generate Pydantic models (backend) and Kotlin data classes (device) from one JSON Schema source in `docs/schemas/` to avoid drift.

Base URL: `https://api.saarthi.example/v1` · JSON · UTF-8 · all timestamps server-side ISO-8601 UTC.

---

## 1. Endpoints

| Method | Path | Purpose |
|---|---|---|
| POST | `/devices/register` | First launch: create install, return device JWT |
| POST | `/voice/token` | Mint a short-lived Wispr client JWT |
| POST | `/sessions` | Start a guidance session |
| POST | `/sessions/{session_id}/events` | **Main loop**: send an event, receive a directive |
| POST | `/sessions/{session_id}/end` | End session, purge transient state |
| GET / PUT | `/preferences` | Read / update user preferences |
| DELETE | `/devices/me` | Delete all data for this install, revoke Wispr tokens |
| GET | `/health` | Liveness + dependency status (Gemini, Wispr, DB) |

Auth: `Authorization: Bearer <device JWT>` on everything except `/devices/register` and `/health`. Add Play Integrity attestation to `/devices/register` before any public release.

---

## 2. Schemas and examples

### 2.1 `POST /devices/register`

```json
// request
{ "app_version": "0.1.0", "android_sdk": 34, "device_model": "Pixel 7", "locale": "ta-IN" }
// response 201
{ "install_id": "inst_7f3c9a…", "device_token": "eyJ…", "expires_at": "2026-12-28T00:00:00Z" }
```

### 2.2 `POST /voice/token`

```json
// response 200
{
  "provider": "wispr",
  "ws_url": "wss://platform-api.wisprflow.ai/api/v1/dash/client_ws",
  "token": "eyJ…",
  "expires_at": "2026-11-28T10:15:00Z",
  "languages": ["ta", "en"],
  "limits": { "max_utterance_s": 20, "remaining_daily_s": 1080 }
}
// 429 when daily limit reached → device switches to fallback recognizer
```

### 2.3 `POST /sessions`

```json
// request
{ "entry_point": "home_mic | bubble_mic | quick_action:whatsapp_help", "ui_locale": "en-IN" }
// response 201
{ "session_id": "sess_01J…", "prefs": { "language": "ta_mixed", "speech_rate": 0.85, "echo_enabled": true } }
```

### 2.4 `POST /sessions/{id}/events` (main loop)

**Request**

```json
{
  "event_seq": 7,
  "type": "UTTERANCE",
  "utterance": {
    "text": "WhatsApp-la font size perusa maathanum",
    "detected_language": "ta",
    "stt_provider": "wispr",
    "stt_latency_ms": 980
  },
  "screen": {
    "snapshot_id": "snap_000412",
    "package": "com.google.android.apps.nexuslauncher",
    "screen_signature": "a91c…",
    "ui_locale_guess": "en",
    "keyboard_visible": false,
    "sensitive": false,
    "truncated": false,
    "elements": [
      { "id": "e3", "role": "link_or_row", "text": "WhatsApp", "desc": null, "view_id": null,
        "clickable": true, "region": "middle_left", "bounds_norm": [0.06, 0.52, 0.27, 0.63] }
    ]
  },
  "task_context": { "current_step_id": null, "last_clicked_id": null }
}
```

Other event bodies replace `utterance` with: `screen_changed: {reason}`, `control: {command}`, `idle: {seconds}`, `sensitive: {entered: true, reason: "otp"}`, `error: {code, detail}`.

**Response (directive)**

```json
{
  "event_seq": 7,
  "directive": {
    "type": "CONFIRM_INTENT",
    "speech_text": "WhatsApp-la ezhuthu perusa pannanum, sariya?",
    "caption_text": "Make WhatsApp text bigger — right?",
    "chips": ["Aama", "Illa"]
  },
  "plan": {
    "plan_version": 1,
    "goal": "Increase WhatsApp font size to Large",
    "app_package": "com.whatsapp",
    "steps": [
      {
        "step_id": "s1", "instruction_key": "open_app",
        "speech_text": "WhatsApp icon-a thodunga.",
        "caption_text": "Tap WhatsApp",
        "target_spec": { "labels": ["WhatsApp"], "roles": ["link_or_row","image_button"] },
        "expected_after": { "package": "com.whatsapp" },
        "risk": "none",
        "assist": { "type": "OPEN_APP", "package": "com.whatsapp" }
      }
    ],
    "completion_check": { "row_subtitle": { "row_label_any": ["Font size"], "subtitle_any": ["Large"] } }
  }
}
```

A `GUIDE_STEP` directive:

```json
{
  "type": "GUIDE_STEP",
  "snapshot_id": "snap_000415",
  "step_id": "s2",
  "step_index": 2, "step_total": 4,
  "target_id": "e7",
  "speech_text": "Mela valadhu pakkam moonu pulliya thodunga.",
  "caption_text": "Tap ⋮ (More options) — top right",
  "highlight": { "style": "ring", "arrow_from": "card" }
}
```

`HOLD`:

```json
{ "type": "HOLD", "reason": "otp_screen",
  "speech_text": "Idhu OTP screen. OTP-a neenga dhaan type pannunga, yaarkittayum sollaadheenga.",
  "caption_text": "OTP screen — type it yourself. Never share it." }
```

### 2.5 Device-side rules for directives

- Drop a directive whose `event_seq` is older than the latest sent.
- Drop `GUIDE_STEP` whose `snapshot_id` ≠ current snapshot; re-resolve locally, or send `SCREEN_CHANGED`.
- `PROPOSE_ACTION` executes only after a local YES, and only if the action type is in the device's allow-list (`OPEN_APP`, later `SCROLL`). The device validates independently of the backend.

---

## 3. Error model

```json
{ "error": { "code": "SESSION_NOT_FOUND", "message": "…", "retryable": false } }
```

| HTTP | code | Device behaviour |
|---|---|---|
| 400 | `INVALID_EVENT` | Log, don't retry |
| 401 | `TOKEN_EXPIRED` | Refresh device token, retry once |
| 404 | `SESSION_NOT_FOUND` | Start a new session, re-send utterance |
| 409 | `STALE_EVENT` | Ignore |
| 429 | `RATE_LIMITED` | Fast path only / fallback STT; show message for new tasks |
| 503 | `UPSTREAM_UNAVAILABLE` | Retry with backoff (0.5 s, 1.5 s), then graceful message |

---

## 4. Database (Postgres)

```sql
create table installs (
  install_id      text primary key,
  created_at      timestamptz not null default now(),
  last_seen_at    timestamptz,
  app_version     text,
  android_sdk     int,
  device_model    text,
  status          text not null default 'active'   -- active | revoked | deleted
);

create table preferences (
  install_id      text primary key references installs on delete cascade,
  language        text not null default 'ta_mixed', -- ta | en | ta_mixed
  caption_script  text not null default 'tamil',     -- tamil | latin | english
  speech_rate     real not null default 0.85,
  guidance_mode   text not null default 'step_by_step',
  echo_enabled    boolean not null default true,
  visual_fallback boolean not null default false,    -- opt-in screenshot to Gemini
  share_contact_names boolean not null default false,
  updated_at      timestamptz not null default now()
);

create table consents (
  install_id      text references installs on delete cascade,
  consent_type    text,            -- a11y_disclosure | mic | visual_fallback | analytics
  version         text,
  granted         boolean,
  at              timestamptz default now(),
  primary key (install_id, consent_type, version)
);

create table sessions (
  session_id      text primary key,
  install_id      text references installs on delete cascade,
  started_at      timestamptz default now(),
  ended_at        timestamptz,
  entry_point     text,
  outcome         text             -- completed | stopped | failed | abandoned
);

create table task_runs (
  task_id         text primary key,
  session_id      text references sessions on delete cascade,
  intent          text,            -- e.g. change_font_size (no free text)
  app_package     text,
  recipe_id       text,
  steps_total     int,
  steps_completed int,
  recoveries      int default 0,
  replans         int default 0,
  gemini_calls    int default 0,
  duration_ms     int,
  outcome         text
);

create table step_events (
  id              bigserial primary key,
  task_id         text references task_runs on delete cascade,
  step_id         text,
  kind            text,            -- shown | verified | wrong_tap | recovered | skipped
  path            text,            -- fast | slow
  latency_ms      int,
  at              timestamptz default now()
);

create table usage_voice (
  install_id      text references installs on delete cascade,
  day             date,
  seconds         int default 0,
  utterances      int default 0,
  fallbacks       int default 0,
  primary key (install_id, day)
);
```

LangGraph checkpoints live in their own tables (Postgres checkpointer) and are deleted on session end.

### What is never stored

Raw audio · transcripts (beyond the live session) · screenshots · full screen text · contact names · message contents · anything from sensitive/denied packages.

### Retention

| Data | Retention |
|---|---|
| LangGraph checkpoint, snapshots, turn text | Until session end (max 30 min idle) |
| sessions, task_runs, step_events | 90 days, then aggregated |
| usage_voice | 13 months (billing reconciliation) |
| installs, preferences, consents | Until user deletes data / uninstall + 90 days inactivity |
