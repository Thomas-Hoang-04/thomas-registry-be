CREATE TABLE schema_version (
    version INTEGER PRIMARY KEY,
    applied_at TEXT NOT NULL
);

CREATE TABLE tags (
    repo TEXT NOT NULL,
    tag TEXT NOT NULL,
    digest TEXT NOT NULL,
    first_seen_at TEXT NOT NULL,
    pushed_at TEXT,
    pushed_by TEXT,
    pull_count INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (repo, tag)
);
CREATE INDEX tags_digest ON tags (digest);

CREATE TABLE images (
    digest TEXT PRIMARY KEY,
    media_type TEXT NOT NULL,
    kind TEXT NOT NULL,
    created_at TEXT
);

CREATE TABLE repo_images (
    repo TEXT NOT NULL,
    digest TEXT NOT NULL,
    pushed_by TEXT,
    pushed_at TEXT,
    pull_count INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (repo, digest)
);

CREATE TABLE image_platforms (
    index_digest TEXT NOT NULL,
    platform_digest TEXT NOT NULL,
    os TEXT,
    arch TEXT,
    variant TEXT,
    is_attestation INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (index_digest, platform_digest)
);

CREATE TABLE manifest_blobs (
    manifest_digest TEXT NOT NULL,
    position INTEGER NOT NULL,
    blob_digest TEXT NOT NULL,
    role TEXT NOT NULL,
    media_type TEXT NOT NULL,
    size_bytes INTEGER NOT NULL,
    command TEXT,
    PRIMARY KEY (manifest_digest, position)
);

CREATE TABLE activity (
    id INTEGER PRIMARY KEY,
    at TEXT NOT NULL,
    source TEXT NOT NULL,
    action TEXT NOT NULL,
    repo TEXT,
    tag TEXT,
    digest TEXT,
    actor TEXT,
    target TEXT,
    result TEXT,
    user_agent TEXT,
    source_addr TEXT,
    method TEXT,
    unexpected TEXT
);
CREATE INDEX activity_repo_at ON activity (repo, at);
CREATE INDEX activity_action_at ON activity (action, at);
CREATE INDEX activity_actor_action_at ON activity (actor, action, at);

CREATE TABLE sessions (
    id_hash TEXT PRIMARY KEY,
    username TEXT NOT NULL,
    created_at TEXT NOT NULL,
    expires_at TEXT NOT NULL,
    last_seen_at TEXT NOT NULL,
    password_at TEXT,
    wrong_passwords INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE passkeys (
    credential_id TEXT PRIMARY KEY,
    username TEXT NOT NULL,
    public_key BLOB NOT NULL,
    sign_count INTEGER NOT NULL,
    transports TEXT,
    aaguid TEXT,
    backed_up INTEGER NOT NULL DEFAULT 0,
    nickname TEXT NOT NULL,
    created_at TEXT NOT NULL,
    last_used_at TEXT
);

CREATE TABLE retention_rules (
    scope TEXT PRIMARY KEY,
    mode TEXT NOT NULL,
    keep_newest INTEGER NOT NULL,
    older_than_days INTEGER,
    protect TEXT NOT NULL,
    updated_by TEXT,
    updated_at TEXT
);

CREATE TABLE scans (
    digest TEXT PRIMARY KEY,
    status TEXT NOT NULL,
    reason TEXT NOT NULL,
    requested_by TEXT,
    queued_at TEXT NOT NULL,
    started_at TEXT,
    scanned_at TEXT,
    error TEXT,
    attempts INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE scan_findings (
    digest TEXT NOT NULL,
    vuln_id TEXT NOT NULL,
    pkg_name TEXT NOT NULL,
    installed TEXT NOT NULL,
    pkg_path TEXT NOT NULL DEFAULT '',
    severity TEXT NOT NULL,
    fixed TEXT,
    title TEXT,
    url TEXT,
    PRIMARY KEY (digest, vuln_id, pkg_name, installed, pkg_path)
);
CREATE INDEX scan_findings_digest ON scan_findings (digest);

INSERT INTO retention_rules (scope, mode, keep_newest, older_than_days, protect)
VALUES ('_default', 'preview', 10, 30, '["latest","v*"]');
