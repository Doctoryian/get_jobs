CREATE TABLE IF NOT EXISTS gj_desktop_config (
    config_key TEXT PRIMARY KEY,
    config_value TEXT,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS gj_desktop_ai_content (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    introduce TEXT NOT NULL DEFAULT '',
    prompt TEXT NOT NULL DEFAULT '',
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);
