CREATE TABLE IF NOT EXISTS gj_resume_import (
    id TEXT PRIMARY KEY NOT NULL,
    original_name TEXT NOT NULL,
    media_type TEXT NOT NULL,
    original BLOB NOT NULL,
    byte_count INTEGER NOT NULL CHECK (byte_count BETWEEN 1 AND 8388608),
    recognition_json TEXT NOT NULL,
    draft_json TEXT NOT NULL,
    created_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS gj_resume_version (
    id TEXT PRIMARY KEY NOT NULL,
    import_id TEXT NOT NULL REFERENCES gj_resume_import(id) ON DELETE RESTRICT,
    label TEXT NOT NULL,
    fields_json TEXT NOT NULL,
    created_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS gj_resume_version_by_import ON gj_resume_version(import_id, created_at);
