CREATE TABLE sync_state (
    last_sync_at TEXT,
    stale INTEGER NOT NULL DEFAULT 0
);
INSERT INTO sync_state DEFAULT VALUES;
