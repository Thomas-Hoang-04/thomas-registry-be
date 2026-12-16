package hub.events

import hub.auth.User
import hub.db.Db
import hub.db.rows
import hub.http.ApiException
import io.ktor.http.HttpStatusCode
import java.sql.ResultSet
import java.util.Base64

private const val PAGE_SIZE = 50
private const val NEWEST_AT = "9999-12-31T23:59:59Z"
private val HUB_DELETES = setOf("remove_tag", "delete_image")
private val FILTERS =
    mapOf(
        "" to "a.action IN ('push', 'pull', 'delete', 'remove_tag', 'delete_image', 'cleanup')",
        "push" to "a.action = 'push'",
        "pull" to "a.action = 'pull'",
        "delete" to "a.action IN ('delete', 'remove_tag', 'delete_image')",
        "cleanup" to "a.action = 'cleanup'",
    )
private val CURSOR = Regex("""(\S+) (\d+)""")

private const val ACTIVITY =
    """
    SELECT a.id, a.at, a.action, a.repo, a.tag, a.digest, nullif(a.actor, '') AS actor, a.target, a.user_agent, a.unexpected,
        CASE WHEN a.tag IS NOT NULL THEN EXISTS (SELECT 1 FROM tags t WHERE t.repo = a.repo AND t.tag = a.tag)
            ELSE EXISTS (SELECT 1 FROM tags t WHERE t.repo = a.repo AND t.digest = a.digest) END AS tag_exists
    FROM activity a
    """
private const val PAGE =
    """
    AND instr(lower(a.repo), lower(?)) > 0 AND (? = '' OR a.repo = ?)
    AND (? = '' OR a.tag = ? OR (a.tag IS NULL AND a.digest = (SELECT t.digest FROM tags t WHERE t.repo = a.repo AND t.tag = ?)))
    AND (a.at < ? OR (a.at = ? AND a.id < ?))
    ORDER BY a.at DESC, a.id DESC LIMIT ?
    """

class ActivityService(
    private val db: Db,
) {
    suspend fun page(
        user: User,
        q: String,
        repo: String,
        tag: String,
        action: String,
        before: String?,
    ): ActivityPage {
        val filter = FILTERS[action] ?: badRequest()
        val (at, id) = before?.let(::cursor) ?: (NEWEST_AT to Int.MAX_VALUE)
        val params = arrayOf<Any>(q, repo, repo, tag, tag, tag, at, at, id, PAGE_SIZE + 1)
        val rows = db.read { rows("$ACTIVITY WHERE $filter $PAGE", *params) { row(it, user.admin) } }
        val items = rows.take(PAGE_SIZE)
        return ActivityPage(items, if (rows.size > PAGE_SIZE) encode(items.last()) else null)
    }
}

private fun row(
    rs: ResultSet,
    admin: Boolean,
): ActivityRow {
    val action = rs.getString("action")
    return ActivityRow(
        id = rs.getLong("id"),
        at = rs.getString("at"),
        action = if (action in HUB_DELETES) "delete" else action,
        repo = rs.getString("repo"),
        tag = rs.getString("tag"),
        digest = rs.getString("digest"),
        actor = if (action == "pull" && !admin) null else rs.getString("actor"),
        client = client(action, rs.getString("target"), rs.getString("user_agent")),
        tagExists = rs.getBoolean("tag_exists"),
        unexpected = if (admin) rs.getString("unexpected") else null,
    )
}

private fun client(
    action: String,
    target: String?,
    userAgent: String?,
): Client? =
    when (action) {
        in HUB_DELETES -> HubClient
        "cleanup" -> RuleClient(target!!)
        else -> userAgent?.ifEmpty { null }?.let { ToolClient(toolLabel(it)) }
    }

private fun encode(row: ActivityRow) = Base64.getUrlEncoder().withoutPadding().encodeToString("${row.at} ${row.id}".toByteArray())

private fun cursor(before: String): Pair<String, Int> {
    val match = runCatching { CURSOR.matchEntire(String(Base64.getUrlDecoder().decode(before))) }.getOrNull() ?: badRequest()
    return match.groupValues[1] to match.groupValues[2].toInt()
}

private fun badRequest(): Nothing = throw ApiException(HttpStatusCode.BadRequest, "bad_request", "Bad request")
