-- Saarthi AI Navigation Knowledge Base (Phase 1)

CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE IF NOT EXISTS nav_apps (
    id              BIGSERIAL PRIMARY KEY,
    package         TEXT NOT NULL,
    display_name    TEXT NOT NULL,
    version_range   TEXT NOT NULL DEFAULT '*',
    oem             TEXT NOT NULL DEFAULT 'generic',
    system_lang     TEXT NOT NULL DEFAULT 'en',
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (package, version_range, oem, system_lang)
);

CREATE TABLE IF NOT EXISTS nav_screens (
    id              BIGSERIAL PRIMARY KEY,
    app_id          BIGINT NOT NULL REFERENCES nav_apps(id) ON DELETE CASCADE,
    package         TEXT NOT NULL,
    version_range   TEXT NOT NULL,
    oem             TEXT NOT NULL,
    system_lang     TEXT NOT NULL,
    signature       TEXT NOT NULL,
    breadcrumb      TEXT,
    window_class    TEXT,
    is_sensitive    BOOLEAN NOT NULL DEFAULT FALSE,
    source          TEXT NOT NULL DEFAULT 'crawl',
    first_seen      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    last_verified   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (app_id, signature),
    UNIQUE (package, version_range, oem, system_lang, signature)
);

CREATE TABLE IF NOT EXISTS nav_elements (
    id                    BIGSERIAL PRIMARY KEY,
    app_id                BIGINT NOT NULL REFERENCES nav_apps(id) ON DELETE CASCADE,
    screen_id             BIGINT NOT NULL REFERENCES nav_screens(id) ON DELETE CASCADE,
    package               TEXT NOT NULL,
    version_range         TEXT NOT NULL,
    oem                   TEXT NOT NULL,
    system_lang           TEXT NOT NULL,
    signature             TEXT NOT NULL,
    selector_key          TEXT NOT NULL,
    resource_id           TEXT,
    text_en               TEXT,
    text_ta               TEXT,
    text_hi               TEXT,
    content_desc          TEXT,
    class_name            TEXT,
    region_hint           TEXT,
    index_among_siblings  INT,
    selectors_json        TEXT NOT NULL DEFAULT '[]',
    control_kind          TEXT,
    is_terminal           BOOLEAN NOT NULL DEFAULT FALSE,
    structural_only       BOOLEAN NOT NULL DEFAULT FALSE,
    UNIQUE (app_id, signature, selector_key)
);

CREATE TABLE IF NOT EXISTS nav_edges (
    id                BIGSERIAL PRIMARY KEY,
    app_id            BIGINT NOT NULL REFERENCES nav_apps(id) ON DELETE CASCADE,
    package           TEXT NOT NULL,
    version_range     TEXT NOT NULL,
    oem               TEXT NOT NULL,
    system_lang       TEXT NOT NULL,
    from_signature    TEXT NOT NULL,
    to_signature      TEXT NOT NULL,
    target_element_id BIGINT REFERENCES nav_elements(id) ON DELETE SET NULL,
    target_json       TEXT NOT NULL,
    selector_key      TEXT NOT NULL,
    action            TEXT NOT NULL DEFAULT 'click',
    source            TEXT NOT NULL,
    verified_count    INT NOT NULL DEFAULT 1,
    fail_count        INT NOT NULL DEFAULT 0,
    last_verified     TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    status            TEXT NOT NULL DEFAULT 'active',
    step_caption      TEXT,
    speech_text       TEXT,
    UNIQUE (app_id, from_signature, to_signature, selector_key, action)
);

CREATE TABLE IF NOT EXISTS nav_destinations (
    pk                  BIGSERIAL PRIMARY KEY,
    id                  TEXT NOT NULL,
    app_id              BIGINT NOT NULL REFERENCES nav_apps(id) ON DELETE CASCADE,
    package             TEXT NOT NULL,
    version_range       TEXT NOT NULL,
    oem                 TEXT NOT NULL,
    system_lang         TEXT NOT NULL,
    screen_signature    TEXT NOT NULL,
    target_control_json TEXT,
    breadcrumb          TEXT NOT NULL,
    descriptions_json   TEXT NOT NULL,
    embedding           VECTOR(768),
    embedding_model     TEXT,
    embedding_version   TEXT,
    sensitive           BOOLEAN NOT NULL DEFAULT FALSE,
    source              TEXT NOT NULL DEFAULT 'recipe',
    needs_review        BOOLEAN NOT NULL DEFAULT FALSE,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (app_id, id),
    UNIQUE (package, version_range, oem, system_lang, id)
);

CREATE INDEX IF NOT EXISTS idx_nav_screens_app_signature
    ON nav_screens (app_id, signature);
CREATE INDEX IF NOT EXISTS idx_nav_screens_key_signature
    ON nav_screens (package, version_range, oem, system_lang, signature);
CREATE INDEX IF NOT EXISTS idx_nav_elements_app_signature
    ON nav_elements (app_id, signature);
CREATE INDEX IF NOT EXISTS idx_nav_edges_from_signature
    ON nav_edges (from_signature);
CREATE INDEX IF NOT EXISTS idx_nav_edges_app_from_sig
    ON nav_edges (app_id, from_signature);
CREATE INDEX IF NOT EXISTS idx_nav_destinations_app_sig
    ON nav_destinations (app_id, screen_signature);
CREATE INDEX IF NOT EXISTS idx_nav_destinations_emb_model
    ON nav_destinations (embedding_model, embedding_version);
CREATE INDEX IF NOT EXISTS idx_nav_destinations_embedding
    ON nav_destinations USING hnsw (embedding vector_cosine_ops);
