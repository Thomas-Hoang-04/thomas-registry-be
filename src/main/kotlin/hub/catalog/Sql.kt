package hub.catalog

import hub.scanning.SEVERE
import hub.scanning.TARGETS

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
    SELECT p.index_digest AS root, p.platform_digest AS digest, p.os, p.arch, p.variant,
        coalesce((
            SELECT SUM(size_bytes) FROM (
                SELECT DISTINCT b.blob_digest, b.size_bytes FROM manifest_blobs b WHERE b.manifest_digest = p.platform_digest
            )
        ), 0) AS size_bytes
    FROM image_platforms p
    WHERE p.is_attestation = 0 AND p.os IS NOT NULL AND p.index_digest IN (SELECT digest FROM tags WHERE repo = ?)
    UNION ALL
    SELECT i.digest, i.digest, i.os, i.arch, i.variant,
        coalesce((
            SELECT SUM(size_bytes) FROM (
                SELECT DISTINCT b.blob_digest, b.size_bytes FROM manifest_blobs b WHERE b.manifest_digest = i.digest
            )
        ), 0) AS size_bytes
    FROM images i
    WHERE i.os IS NOT NULL AND i.digest IN (SELECT digest FROM tags WHERE repo = ?)
    ORDER BY root, os, arch, variant
    """

const val VULNS =
    """
    SELECT s.digest, s.error, $SEVERE
    FROM scans s LEFT JOIN scan_findings f ON f.digest = s.digest
    WHERE s.scanned_at IS NOT NULL AND s.digest IN (SELECT digest FROM ($TARGETS) WHERE repo = ?)
    GROUP BY s.digest
    """

const val IMAGE_DIGEST = "SELECT digest FROM tags WHERE repo = ? AND tag = ?"

const val IMAGE_TAGS =
    "SELECT tag FROM tags WHERE repo = ? AND digest = ? ORDER BY coalesce(pushed_at, first_seen_at) DESC, tag"

const val IMAGE =
    """
    SELECT i.digest, i.media_type, r.pushed_by,
        coalesce(r.pushed_at, (SELECT MIN(t.first_seen_at) FROM tags t WHERE t.repo = ? AND t.digest = i.digest)) AS pushed_at,
        r.pushed_at IS NULL AS approximate,
        (SELECT coalesce(SUM(t.pull_count), 0) FROM tags t WHERE t.repo = ? AND t.digest = i.digest)
            + coalesce(r.pull_count, 0) AS pull_count,
        (SELECT COUNT(*) FROM image_platforms p WHERE p.index_digest = i.digest AND p.is_attestation = 1) AS attestations,
        (SELECT COUNT(*) FROM tags o WHERE o.repo = ? AND o.digest = i.digest AND coalesce(o.pushed_by, '') <> ?) AS others
    FROM images i
    LEFT JOIN repo_images r ON r.repo = ? AND r.digest = i.digest
    WHERE i.digest = ?
    """

const val IMAGE_PLATFORMS =
    """
    SELECT p.os, p.arch, p.variant, i.digest, i.created_at, i.config,
        coalesce((
            SELECT SUM(size_bytes) FROM (
                SELECT DISTINCT b.blob_digest, b.size_bytes FROM manifest_blobs b WHERE b.manifest_digest = i.digest
            )
        ), 0) AS size_bytes
    FROM image_platforms p
    JOIN images i ON i.digest = p.platform_digest
    WHERE p.index_digest = ? AND p.is_attestation = 0 AND p.os IS NOT NULL
    UNION ALL
    SELECT i.os, i.arch, i.variant, i.digest, i.created_at, i.config,
        coalesce((
            SELECT SUM(size_bytes) FROM (
                SELECT DISTINCT b.blob_digest, b.size_bytes FROM manifest_blobs b WHERE b.manifest_digest = i.digest
            )
        ), 0) AS size_bytes
    FROM images i
    WHERE i.digest = ? AND i.os IS NOT NULL
      AND NOT EXISTS (SELECT 1 FROM image_platforms p WHERE p.index_digest = i.digest)
    ORDER BY os, arch, variant
    """

const val IMAGE_LAYERS =
    """
    SELECT manifest_digest, blob_digest, size_bytes, media_type, command
    FROM manifest_blobs
    WHERE role = 'layer'
      AND (
          manifest_digest = ?
          OR manifest_digest IN (SELECT platform_digest FROM image_platforms WHERE index_digest = ? AND is_attestation = 0)
      )
    ORDER BY manifest_digest, position
    """

const val OVERVIEW_COUNTS =
    """
    WITH manifests AS (
        SELECT digest FROM tags
        UNION
        SELECT p.platform_digest FROM tags t JOIN image_platforms p ON p.index_digest = t.digest
    )
    SELECT
        (SELECT COUNT(DISTINCT repo) FROM tags) AS repositories,
        (SELECT COUNT(*) FROM tags) AS tags,
        (SELECT COUNT(DISTINCT t.digest) FROM tags t JOIN images i ON i.digest = t.digest WHERE i.kind = 'image') AS images,
        (SELECT coalesce(SUM(size_bytes), 0) FROM (
            SELECT DISTINCT b.blob_digest, b.size_bytes FROM manifests m JOIN manifest_blobs b ON b.manifest_digest = m.digest
        )) AS stored_bytes
    """

const val RECENT_PUSHES =
    """
    SELECT t.repo, t.tag, t.digest, t.pushed_by, t.pushed_at,
        (t.tag <> 'latest' AND EXISTS (
            SELECT 1 FROM tags l WHERE l.repo = t.repo AND l.digest = t.digest AND l.tag = 'latest'
        )) AS also_latest
    FROM tags t
    JOIN images i ON i.digest = t.digest
    WHERE i.kind = 'image'
      AND t.pushed_by IS NOT NULL
      AND t.pushed_at IS NOT NULL
      AND NOT (
          t.tag = 'latest' AND EXISTS (
              SELECT 1 FROM tags o WHERE o.repo = t.repo AND o.digest = t.digest AND o.tag <> 'latest' AND o.pushed_by IS NOT NULL
          )
      )
    ORDER BY t.pushed_at DESC, t.repo, t.tag
    LIMIT ?
    """

const val NEEDS_ATTENTION =
    """
    SELECT t.repo, t.tag, t.image, $SEVERE
    FROM ($TARGETS) t JOIN scan_findings f ON f.digest = t.digest AND f.severity IN ('critical', 'high')
    GROUP BY t.repo, t.tag, t.digest
    ORDER BY critical DESC, high DESC, t.pushed_at DESC, t.repo, t.tag
    """
