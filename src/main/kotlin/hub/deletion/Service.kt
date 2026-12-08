package hub.deletion

import hub.auth.User
import hub.catalog.canDeleteImage
import hub.catalog.notFound
import hub.db.Activity
import hub.db.Db
import hub.db.Tags
import hub.db.rows
import hub.http.ApiException
import hub.http.TagsChanged
import hub.registry.RegistryClient
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import java.time.Clock
import java.time.temporal.ChronoUnit

private const val TAG = "SELECT digest, coalesce(pushed_by, '') FROM tags WHERE repo = ? AND tag = ?"
private const val TAGS_ON_IMAGE =
    """
    SELECT t.tag, coalesce(t.pushed_by, ''), coalesce(r.pushed_by, '') FROM tags t
    LEFT JOIN repo_images r ON r.repo = t.repo AND r.digest = t.digest
    WHERE t.repo = ? AND t.digest = ?
    ORDER BY coalesce(t.pushed_at, t.first_seen_at) DESC, t.tag
    """

private class OnImage(
    val tag: String,
    val pushedBy: String,
    val imageOwner: String,
)

class DeletionService(
    private val db: Db,
    private val registry: RegistryClient,
    private val clock: Clock,
) {
    private val guard = Mutex()

    suspend fun removeTag(
        user: User,
        repo: String,
        tag: String,
    ) = guard.withLock {
        val (digest, owner) = db.read { rows(TAG, repo, tag) { it.getString(1) to it.getString(2) } }.singleOrNull() ?: notFound()
        if (!user.admin && owner != user.name) throw notOwner()
        registry.untag(repo, tag)
        db.write {
            Tags.deleteWhere { (Tags.repo eq repo) and (Tags.tag eq tag) }
            record(user, "remove_tag", repo, tag, digest)
        }
    }

    suspend fun deleteImage(
        user: User,
        repo: String,
        digest: String,
        expect: Set<String>,
    ) = guard.withLock {
        val tags = db.read { rows(TAGS_ON_IMAGE, repo, digest) { OnImage(it.getString(1), it.getString(2), it.getString(3)) } }
        if (tags.isEmpty()) notFound()
        if (tags.map { it.tag }.toSet() != expect) throw TagsChanged(tags.map { it.tag })
        if (!canDeleteImage(user, tags.first().imageOwner, tags.count { it.pushedBy != user.name })) throw notOwner()
        registry.deleteManifest(repo, digest)
        db.write {
            Tags.deleteWhere { (Tags.repo eq repo) and (Tags.digest eq digest) }
            record(user, "delete_image", repo, null, digest)
        }
    }

    private fun record(
        user: User,
        action: String,
        repo: String,
        tag: String?,
        digest: String,
    ) {
        Activity.insert {
            it[at] = clock.instant().truncatedTo(ChronoUnit.SECONDS).toString()
            it[origin] = "hub"
            it[Activity.action] = action
            it[Activity.repo] = repo
            it[Activity.tag] = tag
            it[Activity.digest] = digest
            it[actor] = user.name
        }
    }

    private fun notOwner() = ApiException(HttpStatusCode.Forbidden, "not_owner", "Only its owner or an admin can delete this")
}
