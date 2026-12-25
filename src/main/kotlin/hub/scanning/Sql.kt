package hub.scanning

private const val ISSUE = "f.vuln_id || ' ' || f.pkg_name || ' ' || f.installed"

const val TARGETS =
    """
    SELECT t.repo, t.tag, t.digest AS image, t.digest, i.os, i.arch, i.variant, coalesce(t.pushed_at, t.first_seen_at) AS pushed_at
    FROM tags t JOIN images i ON i.digest = t.digest WHERE i.os IS NOT NULL
    UNION ALL
    SELECT t.repo, t.tag, t.digest, p.platform_digest, p.os, p.arch, p.variant, coalesce(t.pushed_at, t.first_seen_at)
    FROM tags t JOIN image_platforms p ON p.index_digest = t.digest WHERE p.is_attestation = 0 AND p.os IS NOT NULL
    """

const val SEVERE =
    """
    count(DISTINCT CASE f.severity WHEN 'critical' THEN $ISSUE END) AS critical,
    count(DISTINCT CASE f.severity WHEN 'high' THEN $ISSUE END) AS high
    """

const val COUNTS =
    """
    $SEVERE,
    count(DISTINCT CASE f.severity WHEN 'medium' THEN $ISSUE END) AS medium,
    count(DISTINCT CASE f.severity WHEN 'low' THEN $ISSUE END) AS low
    """

const val COVERAGE =
    """
    SELECT count(DISTINCT t.digest) AS total,
        count(DISTINCT CASE WHEN s.scanned_at IS NOT NULL AND s.error IS NULL THEN t.digest END) AS checked
    FROM ($TARGETS) t LEFT JOIN scans s ON s.digest = t.digest
    """

const val CHECKS =
    """
    WITH refs AS (
        SELECT *, row_number() OVER (PARTITION BY digest ORDER BY pushed_at DESC, repo, tag) AS place FROM ($TARGETS)
    )
    SELECT r.repo || ':' || r.tag AS ref, r.os, r.arch, r.variant, s.*, $COUNTS
    FROM scans s JOIN refs r ON r.digest = s.digest AND r.place = 1 LEFT JOIN scan_findings f ON f.digest = s.digest
    """

const val QUEUE = "$CHECKS WHERE s.status IN ('queued', 'running') GROUP BY s.digest ORDER BY s.queued_at, s.digest"

const val RECENT = "$CHECKS WHERE s.status IN ('done', 'failed') GROUP BY s.digest ORDER BY s.scanned_at DESC, s.digest LIMIT ?"

const val OWNERS =
    """
    SELECT DISTINCT t.digest, coalesce(r.pushed_by, '') AS owner
    FROM ($TARGETS) t LEFT JOIN repo_images r ON r.repo = t.repo AND r.digest = t.image
    WHERE t.repo = ? AND (t.digest = ? OR t.tag = ?)
    """

const val CHECK = "SELECT status, scanned_at, db_updated_at, error FROM scans WHERE digest = ?"

const val FINDINGS =
    """
    SELECT * FROM scan_findings WHERE digest = ?
    ORDER BY CASE severity WHEN 'critical' THEN 0 WHEN 'high' THEN 1 WHEN 'medium' THEN 2 ELSE 3 END,
        fixed IS NULL, pkg_name, vuln_id, installed, pkg_path
    """

const val WINDOW =
    """
    SELECT 1 FROM scans WHERE digest = ? AND started_at <= ?
        AND (scanned_at >= ? OR (status IN ('queued', 'running') AND attempts > 0))
    """
