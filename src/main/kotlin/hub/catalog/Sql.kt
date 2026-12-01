package hub.catalog

const val REPOS =
    """
    WITH manifests AS (
        SELECT repo, digest FROM tags
        UNION
        SELECT t.repo, p.platform_digest FROM tags t JOIN image_platforms p ON p.index_digest = t.digest
    ),
    sizes AS (
        SELECT repo, SUM(size_bytes) AS size_bytes FROM (
            SELECT DISTINCT m.repo, b.blob_digest, b.size_bytes FROM manifests m JOIN manifest_blobs b ON b.manifest_digest = m.digest
        ) GROUP BY repo
    ),
    repos AS (
        SELECT t.repo AS name, COUNT(*) AS tag_count, coalesce(s.size_bytes, 0) AS size_bytes,
            SUM(t.pull_count) + (SELECT coalesce(SUM(r.pull_count), 0) FROM repo_images r WHERE r.repo = t.repo) AS pull_count,
            MAX(t.pushed_at) AS last_pushed_at,
            (SELECT l.pushed_by FROM tags l WHERE l.repo = t.repo ORDER BY l.pushed_at DESC LIMIT 1) AS last_pushed_by
        FROM tags t LEFT JOIN sizes s ON s.repo = t.repo
        GROUP BY t.repo
    )
    SELECT * FROM repos
    """

const val COUNT_REPOS = "SELECT COUNT(DISTINCT repo) FROM tags WHERE instr(lower(repo), lower(?)) > 0"

const val TAGS =
    """
    WITH roots AS (SELECT DISTINCT digest AS root FROM tags WHERE repo = ?),
    manifests AS (
        SELECT root, root AS digest FROM roots
        UNION
        SELECT r.root, p.platform_digest FROM roots r JOIN image_platforms p ON p.index_digest = r.root
    ),
    sizes AS (
        SELECT root, SUM(size_bytes) AS size_bytes FROM (
            SELECT DISTINCT m.root, b.blob_digest, b.size_bytes FROM manifests m JOIN manifest_blobs b ON b.manifest_digest = m.digest
        ) GROUP BY root
    ),
    created AS (
        SELECT m.root, MAX(i.created_at) AS created_at FROM manifests m JOIN images i ON i.digest = m.digest GROUP BY m.root
    )
    SELECT t.tag, t.digest, i.kind, coalesce(s.size_bytes, 0) AS size_bytes, t.pull_count, c.created_at,
        coalesce(t.pushed_at, t.first_seen_at) AS pushed_at, t.pushed_by, t.pushed_at IS NULL AS approximate,
        r.pushed_by AS image_owner,
        (SELECT COUNT(*) FROM tags o WHERE o.repo = t.repo AND o.digest = t.digest AND coalesce(o.pushed_by, '') <> ?) AS others
    FROM tags t
    JOIN images i ON i.digest = t.digest
    LEFT JOIN sizes s ON s.root = t.digest
    LEFT JOIN created c ON c.root = t.digest
    LEFT JOIN repo_images r ON r.repo = t.repo AND r.digest = t.digest
    WHERE t.repo = ?
    ORDER BY i.kind = 'artifact', coalesce(t.pushed_at, t.first_seen_at) DESC, t.tag
    """

const val PLATFORMS =
    """
    SELECT p.index_digest AS root, p.os, p.arch, p.variant FROM image_platforms p
    WHERE p.is_attestation = 0 AND p.index_digest IN (SELECT digest FROM tags WHERE repo = ?)
    UNION ALL
    SELECT i.digest, i.os, i.arch, i.variant FROM images i
    WHERE i.os IS NOT NULL AND i.digest IN (SELECT digest FROM tags WHERE repo = ?)
    ORDER BY root, os, arch, variant
    """
