CREATE TABLE IF NOT EXISTS gj_preview_run (
    id TEXT PRIMARY KEY NOT NULL,
    state TEXT NOT NULL CHECK (state IN ('PREPARED', 'RUNNING', 'COMPLETED', 'CANCELLED', 'INTERRUPTED', 'FAILED')),
    version_id TEXT NOT NULL REFERENCES gj_resume_version(id) ON DELETE RESTRICT,
    version_label TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    started_at INTEGER,
    finished_at INTEGER
);

CREATE UNIQUE INDEX IF NOT EXISTS gj_preview_one_running
    ON gj_preview_run(state) WHERE state='RUNNING';

CREATE TABLE IF NOT EXISTS gj_preview_action (
    run_id TEXT NOT NULL REFERENCES gj_preview_run(id) ON DELETE RESTRICT,
    ordinal INTEGER NOT NULL,
    job_id TEXT NOT NULL,
    title TEXT NOT NULL,
    company TEXT NOT NULL,
    source TEXT NOT NULL,
    kind TEXT NOT NULL CHECK (kind IN ('GREETING', 'APPLICATION')),
    state TEXT NOT NULL CHECK (state IN ('QUEUED', 'SIMULATED', 'SKIPPED', 'NEEDS_REVIEW', 'CANCELLED', 'FAILED')),
    reason TEXT NOT NULL,
    event_at INTEGER,
    PRIMARY KEY (run_id, ordinal),
    UNIQUE (run_id, job_id, kind)
);

CREATE INDEX IF NOT EXISTS gj_preview_action_by_day ON gj_preview_action(event_at, kind, state);

CREATE TABLE IF NOT EXISTS gj_preview_offer (
    id TEXT PRIMARY KEY NOT NULL,
    job_id TEXT NOT NULL,
    title TEXT NOT NULL,
    company TEXT NOT NULL,
    accepted_at INTEGER NOT NULL,
    resumed_at INTEGER
);

CREATE UNIQUE INDEX IF NOT EXISTS gj_preview_one_pause
    ON gj_preview_offer((1)) WHERE resumed_at IS NULL;
