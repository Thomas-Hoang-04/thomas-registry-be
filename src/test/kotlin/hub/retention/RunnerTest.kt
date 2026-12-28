package hub.retention

import hub.SharedLock
import hub.TestClock
import hub.auth.User
import hub.db.Db
import hub.db.Migrations
import hub.db.connect
import hub.db.scalar
import hub.db.update
import hub.registry.RegistryClient
import hub.registry.RegistryUnavailable
import hub.registry.registryHttp
import hub.sync.FakeRegistry
import hub.sync.INDEX
import hub.sync.SINGLE
import hub.sync.SyncService
import hub.testSigner
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.Connection
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

private const val PUSHES =
    """
    UPDATE tags SET pushed_at = '2026-10-01T00:00:00Z' WHERE tag IN ('1.3.0', '0.8.0');
    UPDATE tags SET pushed_at = '2026-10-02T00:00:00Z' WHERE tag = '1.4.2';
    UPDATE tags SET pushed_at = '2026-11-10T00:00:00Z' WHERE tag IN ('latest', '0.9.0');
    """
private const val PUSH_MID_RUN =
    """
    CREATE TRIGGER push_mid_run AFTER INSERT ON activity
    BEGIN UPDATE tags SET pushed_at = '2026-11-11T02:00:00Z' WHERE tag = '1.4.2'; END
    """
private const val CLEANED =
    "SELECT coalesce(group_concat(repo || ':' || tag || ' ' || digest || ' ' || actor || ' ' || target, ', '), '') " +
        "FROM (SELECT * FROM activity WHERE action = 'cleanup' ORDER BY id)"
private const val INDEXED = "SELECT group_concat(tag) FROM (SELECT tag FROM tags ORDER BY repo, tag)"
private val THOMAS = User("thomas", true)
private val KEEP_ONE = RuleBody("live", 1, null, emptyList())

class RunnerTest {
    @TempDir
    lateinit var dir: Path

    private lateinit var database: Database
    private lateinit var registry: FakeRegistry
    private lateinit var retention: RetentionService
    private lateinit var runner: RetentionRunner

    private fun sql(query: String): String = transaction(database) { (connection.connection as Connection).scalar(query) }

    private fun write(sql: String) = transaction(database) { (connection.connection as Connection).update(sql) }

    private fun tags(repo: String) = registry.tags[repo]!!.keys.sorted()

    private fun hub(test: suspend () -> Unit) =
        runBlocking {
            database = connect(dir.resolve("hub.db").toString())
            Migrations.apply(database)
            registry = FakeRegistry()
            registry.tags.getValue("team/app")["1.3.0"] = INDEX
            registry.tags.getValue("team/tool")["0.8.0"] = SINGLE
            val db = Db(database)
            val clock = TestClock(Instant.parse("2026-11-11T02:00:00Z"))
            val client = RegistryClient(registryHttp(registry.engine, "0.8.0"), "http://registry:5000", "hub-bot", testSigner)
            SyncService(db, client, clock).run()
            write(PUSHES)
            retention = RetentionService(db, clock)
            runner = RetentionRunner(db, client, retention, clock, SharedLock(dir.resolve("deletions.lock")))
            test()
        }

    @Test
    fun `a run removes what the live rules pick, and nothing for a rule in preview`() =
        hub {
            retention.save(THOMAS, "team/app", KEEP_ONE)
            runner.run()
            assertEquals(listOf("latest", "sha256-1111.sig"), tags("team/app"))
            assertEquals(listOf("0.8.0", "0.9.0"), tags("team/tool"))
            val app = "team/app:1.3.0 $INDEX retention custom, team/app:1.4.2 $INDEX retention custom"
            assertEquals(app, sql(CLEANED))
            retention.save(THOMAS, DEFAULT_RULE, KEEP_ONE)
            runner.run()
            assertEquals(listOf("0.9.0"), tags("team/tool"))
            assertEquals("$app, team/tool:0.8.0 $SINGLE retention general", sql(CLEANED))
            assertEquals("latest,sha256-1111.sig,0.9.0", sql(INDEXED))
        }

    @Test
    fun `a tag pushed again during the run stays`() =
        hub {
            write(PUSH_MID_RUN)
            retention.save(THOMAS, "team/app", KEEP_ONE)
            runner.run()
            assertEquals(listOf("1.4.2", "latest", "sha256-1111.sig"), tags("team/app"))
            assertEquals("team/app:1.3.0 $INDEX retention custom", sql(CLEANED))
        }

    @Test
    fun `a run stops while the registry is down, and changes nothing`() =
        hub {
            retention.save(THOMAS, "team/app", KEEP_ONE)
            registry.up = false
            assertFailsWith<RegistryUnavailable> { runner.run() }
            assertEquals("1.3.0,1.4.2,latest,sha256-1111.sig,0.8.0,0.9.0", sql(INDEXED))
            assertEquals("", sql(CLEANED))
        }
}
