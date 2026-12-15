CREATE TABLE readmes (
    repo TEXT PRIMARY KEY,
    markdown TEXT NOT NULL,
    updated_by TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE TABLE readme_images (
    id TEXT PRIMARY KEY,
    repo TEXT NOT NULL,
    media_type TEXT NOT NULL,
    bytes BLOB NOT NULL,
    size_bytes INTEGER NOT NULL,
    uploaded_by TEXT NOT NULL,
    uploaded_at TEXT NOT NULL
);
CREATE INDEX readme_images_repo ON readme_images (repo);
