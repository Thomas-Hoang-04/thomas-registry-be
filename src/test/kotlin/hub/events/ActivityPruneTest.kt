package hub.events

import hub.TestClock
import hub.db.Db
import hub.db.Migrations
import hub.db.connect
import hub.db.scalar
import hub.db.update
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.Connection
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

private const val SEED =
    """
    INSERT INTO activity (at, source, action, repo, tag) VALUES
        ('2026-08-13T01:59:59Z', 'registry', 'pull', 'team/app', 'old'),
        ('2026-08-13T02:00:00Z', 'registry', 'push', 'team/app', 'edge'),
        ('2026-01-01T00:00:00Z', 'hub', 'remove_tag', 'team/app', 'removed');
    """

class ActivityPruneTest {
    @TempDir
    lateinit var dir: Path

    @Test
    fun `registry rows older than 90 days go, and hub rows stay`() =
        runBlocking {
            val database = connect(dir.resolve("hub.db").toString())
            Migrations.apply(database)
            transaction(database) { (connection.connection as Connection).update(SEED) }
            ActivityPrune(Db(database), TestClock(Instant.parse("2026-11-11T02:00:00Z"))).run()
            val left =
                transaction(database) {
                    (connection.connection as Connection).scalar("SELECT group_concat(tag) FROM (SELECT tag FROM activity ORDER BY id)")
                }
            assertEquals("edge,removed", left)
        }
}
