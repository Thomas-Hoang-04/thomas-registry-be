package hub.retention

import hub.db.Activity
import hub.db.Db
import hub.db.Tags
import hub.db.rows
import hub.registry.RegistryClient
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.temporal.ChronoUnit

private const val ACTOR = "retention"
private const val PICKED = "SELECT digest FROM tags WHERE repo = ? AND tag = ? AND coalesce(pushed_at, first_seen_at) = ?"

class RetentionRunner(
    private val db: Db,
    private val registry: RegistryClient,
    private val retention: RetentionService,
    private val clock: Clock,
    private val guard: Mutex,
) {
    private val log = LoggerFactory.getLogger(RetentionRunner::class.java)

    suspend fun run() {
        val removed = retention.live().count { guard.withLock { remove(it) } }
        log.info("Retention run finished: $removed tags removed")
    }

    private suspend fun remove(picked: Removal): Boolean {
        val digest = db.read { rows(PICKED, picked.repo, picked.tag, picked.pushedAt) { it.getString(1) } }.singleOrNull() ?: return false
        registry.untag(picked.repo, picked.tag)
        db.write {
            Tags.deleteWhere { (repo eq picked.repo) and (tag eq picked.tag) }
            Activity.insert {
                it[at] = clock.instant().truncatedTo(ChronoUnit.SECONDS).toString()
                it[origin] = "hub"
                it[action] = "cleanup"
                it[repo] = picked.repo
                it[tag] = picked.tag
                it[Activity.digest] = digest
                it[actor] = ACTOR
                it[target] = picked.rule
            }
        }
        return true
    }
}
