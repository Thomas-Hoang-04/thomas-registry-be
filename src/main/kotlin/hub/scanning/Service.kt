package hub.scanning

import hub.auth.User
import hub.catalog.notFound
import hub.db.Db
import hub.db.rows
import hub.http.ApiException
import io.ktor.http.HttpStatusCode
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import java.sql.ResultSet
import java.time.Duration
import java.time.Instant

private const val RECENT_LIMIT = 20
private val NEVER_CHECKED = Scan("none", null, null, null, null, emptyList())

class ScanService(
    private val db: Db,
    private val queue: ScanQueue,
    private val server: suspend () -> ServerStatus,
) {
    suspend fun status(): ScannerStatus {
        val scanner = server()
        return db.read {
            ScannerStatus(
                scanner = if (scanner.up) "up" else "down",
                dbUpdatedAt = scanner.dbUpdatedAt,
                images = rows(COVERAGE) { Coverage(it.getInt("checked"), it.getInt("total")) }.single(),
                queue = rows(QUEUE, map = ::queued),
                recent = rows(RECENT, RECENT_LIMIT, map = ::recent),
            )
        }
    }

    suspend fun scan(
        repo: String,
        digest: String,
    ): Scan =
        db.read {
            owners(repo, digest, "")
            val issues = issues(digest)
            rows(CHECK, digest) { rs ->
                val error = rs.getString("error")
                val scannedAt = rs.getString("scanned_at")
                val counts = if (scannedAt == null || error != null) null else counts(issues)
                Scan(rs.getString("status"), scannedAt, rs.getString("db_updated_at"), counts, error, issues)
            }.singleOrNull() ?: NEVER_CHECKED
        }

    suspend fun request(
        user: User,
        repo: String,
        digest: String,
        tag: String,
    ) {
        val found = db.read { owners(repo, digest, tag) }
        if (!user.admin && found.none { (_, owner) -> owner == user.name }) {
            throw ApiException(HttpStatusCode.Forbidden, "not_owner", "Only its owner or an admin can check this")
        }
        queue.addAsked(found.map { (platform) -> platform }.distinct(), user.name)
    }
}

private fun JdbcTransaction.owners(
    repo: String,
    digest: String,
    tag: String,
) = rows(OWNERS, repo, digest, tag) { it.getString("digest") to it.getString("owner") }.ifEmpty { notFound() }

private fun JdbcTransaction.issues(digest: String): List<Issue> =
    rows(FINDINGS, digest, map = ::issue)
        .groupBy { Triple(it.id, it.pkg, it.installed) }
        .values
        .map { copies -> copies.first().copy(paths = copies.flatMap { it.paths }) }

private fun counts(issues: List<Issue>): Counts {
    fun of(severity: String) = issues.count { it.severity == severity }
    return Counts(of("critical"), of("high"), of("medium"), of("low"))
}

private fun platform(rs: ResultSet) = CheckPlatform(rs.getString("os"), rs.getString("arch"), rs.getString("variant"))

private fun queued(rs: ResultSet) =
    QueuedCheck(
        ref = rs.getString("ref"),
        digest = rs.getString("digest"),
        platform = platform(rs),
        reason = rs.getString("reason"),
        requestedBy = rs.getString("requested_by"),
        status = rs.getString("status"),
    )

private fun recent(rs: ResultSet): RecentCheck {
    val error = rs.getString("error")
    val counts = Counts(rs.getInt("critical"), rs.getInt("high"), rs.getInt("medium"), rs.getInt("low"))
    val finishedAt = rs.getString("scanned_at")
    return RecentCheck(
        ref = rs.getString("ref"),
        digest = rs.getString("digest"),
        platform = platform(rs),
        counts = if (error == null) counts else null,
        tookMs = Duration.between(Instant.parse(rs.getString("started_at")), Instant.parse(finishedAt)).toMillis(),
        finishedAt = finishedAt,
        error = error,
    )
}

private fun issue(rs: ResultSet) =
    Issue(
        id = rs.getString("vuln_id"),
        severity = rs.getString("severity"),
        pkg = rs.getString("pkg_name"),
        installed = rs.getString("installed"),
        fixed = rs.getString("fixed"),
        title = rs.getString("title"),
        url = rs.getString("url"),
        paths = listOf(rs.getString("pkg_path")).filter { it.isNotEmpty() },
        description = rs.getString("description"),
        cvssScore = rs.getDouble("cvss_score").takeUnless { rs.wasNull() },
        cvssVector = rs.getString("cvss_vector"),
        publishedAt = rs.getString("published_at"),
        fixStatus = rs.getString("status"),
    )
