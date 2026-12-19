ALTER TABLE sessions ADD COLUMN mfa_setup INTEGER NOT NULL DEFAULT 0;
DELETE FROM sessions;

CREATE TABLE mfa_totp (
    username TEXT PRIMARY KEY,
    secret_enc BLOB NOT NULL,
    last_step INTEGER NOT NULL,
    created_at TEXT NOT NULL,
    passkey_first INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE mfa_recovery_codes (
    username TEXT NOT NULL,
    code_hash TEXT NOT NULL,
    used_at TEXT,
    PRIMARY KEY (username, code_hash)
);

CREATE TABLE access_tokens (
    id TEXT PRIMARY KEY,
    username TEXT NOT NULL,
    name TEXT NOT NULL,
    token_hash TEXT NOT NULL,
    scope TEXT NOT NULL,
    created_at TEXT NOT NULL,
    expires_at TEXT,
    last_used_at TEXT,
    last_used_addr TEXT,
    UNIQUE (username, name)
);
CREATE INDEX access_tokens_token_hash ON access_tokens (token_hash);

CREATE TABLE system_accounts (
    username TEXT PRIMARY KEY,
    description TEXT,
    scopes TEXT NOT NULL,
    secret_hash TEXT NOT NULL,
    created_by TEXT NOT NULL,
    created_at TEXT NOT NULL,
    last_used_at TEXT
);
CREATE INDEX system_accounts_secret_hash ON system_accounts (secret_hash);
