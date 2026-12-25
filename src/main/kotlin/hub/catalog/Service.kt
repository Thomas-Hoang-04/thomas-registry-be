package hub.catalog

import hub.auth.User
import hub.db.Db
import hub.db.rows
import hub.http.ApiException
import io.ktor.http.HttpStatusCode
import java.sql.ResultSet

private const val MAX_PAGE_SIZE = 100
private val ORDER =
    mapOf(
        "name" to "name",
        "pushed" to "last_pushed_at DESC, name",
        "size" to "size_bytes DESC, name",
        "pulls" to "pull_count DESC, name",
    )
private val NOT_CHECKED = Vulns("none", 0, 0)
private val STATUSES = listOf("failed", "none", "done")

class CatalogService(
    private val db: Db,
    private val stale: () -> Boolean,
) {
    suspend fun repos(
        q: String,
        sort: String,
        page: Int,
        size: Int,
    ): RepoPage {
        val order = ORDER[sort] ?: badRequest()
        if (page < 1 || size !in 1..MAX_PAGE_SIZE) badRequest()
        return db.read {
            val items =
                rows(
                    "$REPOS WHERE instr(lower(name), lower(?)) > 0 ORDER BY $order LIMIT ? OFFSET ?",
                    q,
                    size,
                    (page - 1) * size,
                    map = ::repo,
                )
            RepoPage(items, rows(COUNT_REPOS, q) { it.getInt(1) }.single(), stale())
        }
    }

    suspend fun repo(
        name: String,
        user: User,
    ): RepoDetail =
        db.read {
            val repo = rows("$REPOS WHERE name = ?", name, map = ::repo).singleOrNull() ?: notFound()
            val vulns = rows(VULNS, name) { it.getString("digest") to vulns(it) }.toMap()
            val platforms = rows(PLATFORMS, name, name) { it.getString("root") to platform(it, vulns) }.groupBy({ it.first }, { it.second })
            val tags = rows(TAGS, name, user.name, name) { tag(it, platforms, user) }
            RepoDetail(repo.name, repo.tagCount, repo.sizeBytes, repo.pullCount, repo.lastPushedAt, repo.lastPushedBy, tags, stale())
        }
}

private fun badRequest(): Nothing = throw ApiException(HttpStatusCode.BadRequest, "bad_request", "Bad request")

internal fun canDeleteImage(
    user: User,
    owner: String?,
    others: Int,
) = user.admin || (owner == user.name && others == 0)

internal fun notFound(): Nothing = throw ApiException(HttpStatusCode.NotFound, "not_found", "Not found")

private fun vulns(rs: ResultSet) = Vulns(if (rs.getString("error") == null) "done" else "failed", rs.getInt("critical"), rs.getInt("high"))

private fun worst(platforms: List<Vulns>): Vulns {
    val worst = platforms.maxWithOrNull(compareBy({ it.critical }, { it.high })) ?: return NOT_CHECKED
    return worst.copy(status = STATUSES.first { status -> platforms.any { it.status == status } })
}

private fun platform(
    rs: ResultSet,
    vulns: Map<String, Vulns>,
) = Platform(
    rs.getString("os"),
    rs.getString("arch"),
    rs.getString("variant"),
    rs.getString("digest"),
    rs.getLong("size_bytes"),
    vulns[rs.getString("digest")] ?: NOT_CHECKED,
    false,
)

private fun repo(rs: ResultSet) =
    Repo(
        rs.getString("name"),
        rs.getInt("tag_count"),
        rs.getLong("size_bytes"),
        rs.getInt("pull_count"),
        rs.getString("last_pushed_at"),
        rs.getString("last_pushed_by"),
    )

private fun tag(
    rs: ResultSet,
    platforms: Map<String, List<Platform>>,
    user: User,
): TagRow {
    val image = rs.getString("kind") == "image"
    val pushedBy = rs.getString("pushed_by")
    val owner = rs.getString("image_owner")
    val canCheck = image && (user.admin || owner == user.name)
    val onImage = platforms[rs.getString("digest")].orEmpty().map { it.copy(canCheck = canCheck) }
    return TagRow(
        tag = rs.getString("tag"),
        digest = rs.getString("digest"),
        kind = rs.getString("kind"),
        platforms = onImage,
        sizeBytes = rs.getLong("size_bytes"),
        pullCount = rs.getInt("pull_count"),
        createdAt = rs.getString("created_at"),
        pushedAt = rs.getString("pushed_at"),
        pushedBy = pushedBy,
        approximate = rs.getBoolean("approximate"),
        vulns = if (image) worst(onImage.map { it.vulns }) else null,
        canRemoveTag = user.admin || pushedBy == user.name,
        canDeleteImage = canDeleteImage(user, owner, rs.getInt("others")),
        canCheck = canCheck,
    )
}
