-- Saarthi AI initial Postgres schema (06 §4)

CREATE TABLE IF NOT EXISTS installs (
    install_id      TEXT PRIMARY KEY,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    last_seen_at    TIMESTAMPTZ,
    app_version     TEXT,
    android_sdk     INT,
    device_model    TEXT,
    status          TEXT NOT NULL DEFAULT 'active'
);

CREATE TABLE IF NOT EXISTS preferences (
    install_id          TEXT PRIMARY KEY REFERENCES installs ON DELETE CASCADE,
    language            TEXT NOT NULL DEFAULT 'ta_mixed',
    caption_script      TEXT NOT NULL DEFAULT 'tamil',
    speech_rate         REAL NOT NULL DEFAULT 0.85,
    guidance_mode       TEXT NOT NULL DEFAULT 'step_by_step',
    echo_enabled        BOOLEAN NOT NULL DEFAULT TRUE,
    visual_fallback     BOOLEAN NOT NULL DEFAULT FALSE,
    share_contact_names BOOLEAN NOT NULL DEFAULT FALSE,
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS consents (
    install_id      TEXT REFERENCES installs ON DELETE CASCADE,
    consent_type    TEXT,
    version         TEXT,
    granted         BOOLEAN NOT NULL,
    at              TIMESTAMPTZ DEFAULT NOW(),
    PRIMARY KEY (install_id, consent_type, version)
);

CREATE TABLE IF NOT EXISTS sessions (
    session_id          TEXT PRIMARY KEY,
    install_id          TEXT REFERENCES installs ON DELETE CASCADE,
    started_at          TIMESTAMPTZ DEFAULT NOW(),
    ended_at            TIMESTAMPTZ,
    entry_point         TEXT,
    outcome             TEXT,
    last_event_seq      INT NOT NULL DEFAULT 0,
    last_response_json  TEXT
);

CREATE TABLE IF NOT EXISTS task_runs (
    task_id         TEXT PRIMARY KEY,
    session_id      TEXT REFERENCES sessions ON DELETE CASCADE,
    intent          TEXT,
    app_package     TEXT,
    recipe_id       TEXT,
    steps_total     INT,
    steps_completed INT,
    recoveries      INT DEFAULT 0,
    replans         INT DEFAULT 0,
    gemini_calls    INT DEFAULT 0,
    duration_ms     INT,
    outcome         TEXT
);

CREATE TABLE IF NOT EXISTS step_events (
    id              BIGSERIAL PRIMARY KEY,
    task_id         TEXT REFERENCES task_runs ON DELETE CASCADE,
    step_id         TEXT,
    kind            TEXT,
    path            TEXT,
    latency_ms      INT,
    at              TIMESTAMPTZ DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS usage_voice (
    install_id      TEXT REFERENCES installs ON DELETE CASCADE,
    day             TEXT,
    seconds         INT DEFAULT 0,
    utterances      INT DEFAULT 0,
    token_mints     INT DEFAULT 0,
    fallbacks       INT DEFAULT 0,
    PRIMARY KEY (install_id, day)
);

CREATE TABLE IF NOT EXISTS langgraph_checkpoints (
    session_id      TEXT PRIMARY KEY REFERENCES sessions ON DELETE CASCADE,
    checkpoint_json TEXT NOT NULL DEFAULT '{}',
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
