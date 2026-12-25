package hub.events

import hub.db.Db
import hub.db.rows
import hub.scanning.WINDOW
import hub.sync.IndexQueue
import org.jetbrains.exposed.v1.core.TextColumnType

private const val SET_TAG =
    "INSERT INTO tags (repo, tag, digest, first_seen_at, pushed_at, pushed_by) VALUES (?, ?, ?, ?, ?, ?) " +
        "ON CONFLICT (repo, tag) DO UPDATE SET digest = excluded.digest, pushed_at = excluded.pushed_at, pushed_by = excluded.pushed_by"
private const val SET_IMAGE_OWNER =
    "INSERT INTO repo_images (repo, digest, pushed_by, pushed_at) VALUES (?, ?, ?, ?) " +
        "ON CONFLICT (repo, digest) DO UPDATE SET pushed_by = excluded.pushed_by, pushed_at = excluded.pushed_at " +
        "WHERE repo_images.pushed_at IS NULL"
private const val DELAY_SECONDS = 60L

class EventService(
    private val db: Db,
    private val bot: String,
    private val rules: BotRules,
    private val pulls: PullCounter,
    private val queue: IndexQueue,
) {
    suspend fun apply(event: Event) {
        when (event.action) {
            "push" -> push(event)
            "pull" -> pull(event)
            "delete" -> delete(event)
        }
    }

    private suspend fun push(event: Event) {
        val repo = event.target.repository
        val tag = event.target.tag ?: return
        val digest = event.target.digest
        val at = event.at.toString()
        val by = event.actor.name
        db.write {
            exec(SET_TAG, listOf(repo, tag, digest, at, at, by).map { TextColumnType() to it })
            exec(SET_IMAGE_OWNER, listOf(repo, digest, by, at).map { TextColumnType() to it })
            record(event, digest)
        }
        queue.syncSoon(repo)
    }

    private suspend fun pull(event: Event) {
        val broken = if (event.actor.name == bot) broken(event) ?: return else null
        pulls.count(event, broken)
    }

    private suspend fun broken(pull: Event) = rules.broken(pull) ?: "timing".takeIf { rules.fromTrivy(pull) && !checked(pull) }

    private suspend fun checked(pull: Event) =
        db.read {
            rows(
                WINDOW,
                pull.target.digest,
                pull.at.toString(),
                pull.at.minusSeconds(DELAY_SECONDS).toString(),
            ) { it.getInt(1) }.isNotEmpty()
        }

    private suspend fun delete(event: Event) {
        queue.syncSoon(event.target.repository)
        if (event.actor.name != bot) db.write { record(event, event.target.digest.ifEmpty { null }) }
    }
}
