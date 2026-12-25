package hub.scanning

import hub.db.Db
import hub.db.ScanFindings
import hub.db.Scans
import hub.db.rows
import org.jetbrains.exposed.v1.core.TextColumnType
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Clock
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

private const val MAX_STARTS = 2
private const val EVER = ""
private const val NEVER = "9999"
private const val AGAIN =
    """
    ON CONFLICT (digest) DO UPDATE SET
        status = 'queued', reason = excluded.reason, requested_by = excluded.requested_by, queued_at = excluded.queued_at, attempts = 0
    WHERE scans.status IN ('done', 'failed')
    """
private const val ADD =
    """
    INSERT INTO scans (digest, status, reason, queued_at)
    SELECT DISTINCT digest, 'queued', ?, ? FROM ($TARGETS)
    WHERE digest NOT IN (SELECT digest FROM scans WHERE queued_at >= ?)
    $AGAIN
    """
private const val ASK = "INSERT INTO scans (digest, status, reason, requested_by, queued_at) VALUES (?, 'queued', 'manual', ?, ?) $AGAIN"
private const val NEXT =
    """
    SELECT s.digest, t.repo, s.attempts FROM scans s JOIN ($TARGETS) t ON t.digest = s.digest
    WHERE s.status = 'queued' ORDER BY s.queued_at, s.digest, t.pushed_at DESC, t.repo LIMIT 1
    """
private const val RUNNING = "SELECT digest, attempts FROM scans WHERE status = 'running'"
private const val ADD_FINDING =
    """
    INSERT INTO scan_findings (
        digest, vuln_id, pkg_name, installed, pkg_path, severity, fixed,
        title, url, description, cvss_score, cvss_vector, published_at, status
    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING
    """

data class Check(
    val digest: String,
    val repo: String,
    val starts: Int,
)

class ScanQueue(
    private val db: Db,
    private val clock: Clock,
    private val zone: ZoneId,
    private val nightAt: LocalTime,
) {
    suspend fun addNew() = add("push", EVER)

    suspend fun addNight() = add("nightly", NEVER)

    suspend fun addMissed() {
        val now = clock.instant().atZone(zone)
        val tonight = now.with(nightAt)
        val last = if (tonight > now) tonight.minusDays(1) else tonight
        add("nightly", last.toInstant().toString())
    }

    suspend fun addAsked(
        digests: List<String>,
        user: String,
    ) = db.write {
        digests.forEach { digest -> exec(ASK, listOf(digest, user, now()).map { TextColumnType() to it }) }
    }

    suspend fun next(): Check? =
        db.read { rows(NEXT) { Check(it.getString("digest"), it.getString("repo"), it.getInt("attempts")) } }.singleOrNull()

    suspend fun start(check: Check): Check {
        val starts = check.starts + 1
        db.write {
            Scans.update({ Scans.digest eq check.digest }) {
                it[status] = "running"
                it[attempts] = starts
                if (starts == 1) it[startedAt] = now()
            }
        }
        return check.copy(starts = starts)
    }

    suspend fun finish(
        check: Check,
        outcome: Outcome,
        dbUpdatedAt: String?,
    ) = db.write {
        when (outcome) {
            is Checked -> store(check.digest, outcome.findings, null, dbUpdatedAt)
            is Failed -> store(check.digest, emptyList(), outcome.error)
            is Interrupted -> interrupt(check.digest, check.starts, outcome.error)
        }
    }

    suspend fun resume() =
        db.write {
            rows(RUNNING) { it.getString("digest") to it.getInt("attempts") }
                .forEach { (digest, starts) -> interrupt(digest, starts, "scan_error") }
        }

    private suspend fun add(
        reason: String,
        queuedSince: String,
    ) {
        db.write { exec(ADD, listOf(reason, now(), queuedSince).map { TextColumnType() to it }) }
    }

    private fun JdbcTransaction.interrupt(
        digest: String,
        starts: Int,
        error: String,
    ) {
        if (starts >= MAX_STARTS) return store(digest, emptyList(), error)
        Scans.update({ Scans.digest eq digest }) { it[status] = "queued" }
    }

    private fun JdbcTransaction.store(
        digest: String,
        findings: List<Finding>,
        failure: String?,
        dataFrom: String? = null,
    ) {
        ScanFindings.deleteWhere { ScanFindings.digest eq digest }
        for ((
            id1, pkg, installed, path, severity, fixed,
            status, title, description, url, publishedAt, cvssScore, cvssVector,
        ) in findings) {
            val row =
                listOf(
                    ScanFindings.digest to digest,
                    ScanFindings.vulnId to id1,
                    ScanFindings.pkgName to pkg,
                    ScanFindings.installed to installed,
                    ScanFindings.pkgPath to path,
                    ScanFindings.severity to severity,
                    ScanFindings.fixed to fixed,
                    ScanFindings.title to title,
                    ScanFindings.url to url,
                    ScanFindings.description to description,
                    ScanFindings.cvssScore to cvssScore,
                    ScanFindings.cvssVector to cvssVector,
                    ScanFindings.publishedAt to publishedAt,
                    ScanFindings.status to status,
                )
            exec(ADD_FINDING, row.map { (column, value) -> column.columnType to value })
        }
        Scans.update({ Scans.digest eq digest }) {
            it[status] = if (failure == null) "done" else "failed"
            it[scannedAt] = now()
            it[error] = failure
            it[dbUpdatedAt] = dataFrom
        }
    }

    private fun now() = clock.instant().truncatedTo(ChronoUnit.SECONDS).toString()
}
