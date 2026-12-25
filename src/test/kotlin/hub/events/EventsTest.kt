package hub.events

import hub.TestClock
import hub.db.Db
import hub.db.Migrations
import hub.db.connect
import hub.db.scalar
import hub.db.update
import hub.registry.RegistryClient
import hub.registry.registryHttp
import hub.sync.AMD64
import hub.sync.ARM64
import hub.sync.FakeRegistry
import hub.sync.INDEX
import hub.sync.IndexQueue
import hub.sync.SINGLE
import hub.sync.SyncService
import hub.testSigner
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.Connection
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

private const val NEW = "sha256:7777"
private const val PULLS = "SELECT COUNT(*) FROM activity WHERE action = 'pull'"
private const val TAG_PULLS = "SELECT group_concat(tag || ' ' || pull_count, ', ') FROM tags WHERE digest = '$INDEX'"
private const val INDEX_PULLS = "SELECT pull_count FROM repo_images WHERE repo = 'team/app' AND digest = '$INDEX'"
private const val CHECKING =
    "INSERT INTO scans (digest, status, reason, queued_at, started_at, attempts) " +
        "VALUES ('$ARM64', 'running', 'push', '2026-11-12T02:59:00Z', '2026-11-12T03:00:00Z', 1)"

class EventsTest {
    @TempDir
    lateinit var dir: Path

    private val registry = FakeRegistry()
    private val synced = mutableListOf<String>()
    private lateinit var database: Database
    private lateinit var sync: SyncService
    private lateinit var events: EventService

    private fun hub(test: suspend TestScope.() -> Unit) =
        runTest {
            database = connect(dir.resolve("hub.db").toString())
            Migrations.apply(database)
            val db = Db(database)
            val client = RegistryClient(registryHttp(registry.engine, "0.3.0"), "http://registry:5000", "hub-bot", testSigner)
            sync = SyncService(db, client, TestClock(Instant.parse("2026-11-12T02:00:00Z")))
            sync.run()
            val rules = BotRules("172.28.0.0/24", HUB_AGENT, TRIVY_AGENT)
            events = EventService(db, "hub-bot", rules, PullCounter(db), IndexQueue(backgroundScope) { synced += it })
            test()
        }

    private fun read(sql: String) = transaction(database) { (connection.connection as Connection).scalar(sql) }

    private fun write(sql: String) = transaction(database) { (connection.connection as Connection).update(sql) }

    private suspend fun pull(
        tag: String? = null,
        digest: String = INDEX,
        addr: String = OUTSIDE,
        second: Int = 5,
        method: String = "GET",
    ) = events.apply(event("pull", tag = tag, digest = digest, addr = addr, method = method, at = "2026-11-12T03:00:%02dZ".format(second)))

    @Test
    fun `a push sets the tag's owner each time, and the image's once in each repository`() =
        hub {
            events.apply(event("push", tag = "2.0.0", digest = NEW, actor = "minh", addr = "203.0.113.7:51000", method = "PUT"))
            events.apply(event("push", "team/tool", "2.0.0", NEW, method = "PUT"))
            events.apply(event("push", tag = "2.0.0", digest = NEW, method = "PUT", at = "2026-11-12T03:10:00Z"))
            val tag = "SELECT first_seen_at || ' ' || pushed_at || ' ' || pushed_by FROM tags WHERE tag = '2.0.0'"
            assertEquals("2026-11-12T03:00:05Z 2026-11-12T03:10:00Z thomas", read("$tag AND repo = 'team/app'"))
            val owners = "SELECT group_concat(repo || ' ' || pushed_by || ' ' || pushed_at, ', ') FROM repo_images WHERE digest = '$NEW'"
            assertEquals("team/app minh 2026-11-12T03:00:05Z, team/tool thomas 2026-11-12T03:00:05Z", read(owners))
            val row = "source = 'registry' AND action = 'push' AND tag = '2.0.0' AND digest = '$NEW' AND method = 'PUT'"
            assertEquals("3", read("SELECT COUNT(*) FROM activity WHERE $row AND user_agent LIKE 'docker/27.3.1 %'"))
            assertEquals("1", read("SELECT COUNT(*) FROM activity WHERE actor = 'minh' AND source_addr = '203.0.113.7'"))
            delay(3.seconds)
            assertEquals(setOf("team/app", "team/tool"), synced.toSet())
        }

    @Test
    fun `a push the full sync saw before its event gets its owners from the event`() =
        hub {
            registry.tags.getValue("team/app")["latest"] = SINGLE
            sync.run()
            events.apply(event("push", tag = "latest", digest = SINGLE, actor = "minh", method = "PUT"))
            events.apply(event("push", tag = "1.4.3", digest = SINGLE, method = "PUT"))
            sync.run()
            assertEquals("minh", read("SELECT pushed_by FROM tags WHERE repo = 'team/app' AND tag = 'latest'"))
            assertEquals("minh", read("SELECT pushed_by FROM repo_images WHERE repo = 'team/app' AND digest = '$SINGLE'"))
        }

    @Test
    fun `a push with no tag is dropped`() =
        hub {
            events.apply(event("push", digest = AMD64, method = "PUT"))
            delay(3.seconds)
            assertEquals("0", read("SELECT COUNT(*) FROM activity"))
            assertEquals(emptySet(), synced.toSet())
        }

    @Test
    fun `a pull by tag and the digests after it count once`() =
        hub {
            pull("1.4.2")
            pull(second = 6)
            pull(digest = ARM64, second = 7)
            assertEquals("1.4.2 1, latest 0", read(TAG_PULLS))
            assertEquals("0", read(INDEX_PULLS))
            assertEquals("1", read("$PULLS AND tag = '1.4.2' AND digest = '$INDEX' AND actor = 'thomas' AND unexpected IS NULL"))
            assertEquals("1", read(PULLS))
        }

    @Test
    fun `a lookup of a tag or a digest counts nothing`() =
        hub {
            pull("1.4.2", method = "HEAD")
            pull(second = 6, method = "HEAD")
            assertEquals("1.4.2 0, latest 0", read(TAG_PULLS))
            assertEquals("0", read(INDEX_PULLS))
            assertEquals("0", read(PULLS))
        }

    @Test
    fun `a lookup and the fetches after it are one pull of that tag`() =
        hub {
            pull("latest", method = "HEAD")
            pull("1.4.2", second = 6, method = "HEAD")
            pull(second = 7)
            pull(digest = ARM64, second = 8)
            assertEquals("1.4.2 1, latest 0", read(TAG_PULLS))
            assertEquals("0", read(INDEX_PULLS))
            assertEquals("1", read("$PULLS AND tag = '1.4.2' AND digest = '$INDEX' AND method = 'GET' AND at = '2026-11-12T03:00:07Z'"))
            assertEquals("1", read(PULLS))
        }

    @Test
    fun `a fetch 31 seconds after its lookup is a pull by digest`() =
        hub {
            pull("latest", method = "HEAD")
            pull(second = 36)
            assertEquals("1.4.2 0, latest 0", read(TAG_PULLS))
            assertEquals("1", read(INDEX_PULLS))
        }

    @Test
    fun `a lookup with hub-bot's password from outside is kept as unexpected`() =
        hub {
            events.apply(event("pull", tag = "1.4.2", digest = INDEX, actor = "hub-bot", method = "HEAD"))
            events.apply(event("pull", digest = INDEX, actor = "hub-bot"))
            assertEquals("1.4.2 1, latest 0", read(TAG_PULLS))
            assertEquals("1", read("$PULLS AND actor = 'hub-bot' AND unexpected = 'address' AND method = 'HEAD'"))
            assertEquals("1", read(PULLS))
        }

    @Test
    fun `a pull by digest counts on the image, not on a tag`() =
        hub {
            pull()
            pull(digest = ARM64, second = 6)
            assertEquals("1.4.2 0, latest 0", read(TAG_PULLS))
            assertEquals("1", read(INDEX_PULLS))
            assertEquals("1", read("$PULLS AND tag IS NULL AND digest = '$INDEX'"))
            assertEquals("1", read(PULLS))
        }

    @Test
    fun `a platform pulled on its own counts toward its index`() =
        hub {
            pull(digest = ARM64)
            assertEquals("1", read(INDEX_PULLS))
            assertEquals("1", read("$PULLS AND tag IS NULL AND digest = '$INDEX'"))
        }

    @Test
    fun `two clients at once are two pulls`() =
        hub {
            pull("1.4.2")
            pull("1.4.2", addr = "198.51.100.9")
            pull(second = 6)
            pull(addr = "198.51.100.9", second = 6)
            pull(digest = ARM64, second = 7)
            pull(digest = AMD64, addr = "198.51.100.9", second = 7)
            assertEquals("1.4.2 2, latest 0", read(TAG_PULLS))
            assertEquals("0", read(INDEX_PULLS))
            assertEquals("2", read(PULLS))
        }

    @Test
    fun `the same tag twice is two pulls, and a digest 31 seconds later is a third`() =
        hub {
            pull("latest")
            pull(second = 6)
            pull("latest", second = 20)
            pull(second = 21)
            pull(second = 52)
            assertEquals("1.4.2 0, latest 2", read(TAG_PULLS))
            assertEquals("1", read(INDEX_PULLS))
            assertEquals("3", read(PULLS))
        }

    @Test
    fun `the hub's own pulls are dropped, and one it didn't make is kept as unexpected`() =
        hub {
            write(CHECKING)
            events.apply(event("pull", tag = "1.4.2", digest = INDEX, actor = "hub-bot", addr = INSIDE, agent = HUB_AGENT, method = "HEAD"))
            events.apply(event("pull", digest = ARM64, actor = "hub-bot", addr = INSIDE, agent = TRIVY_AGENT))
            assertEquals("0", read(PULLS))
            events.apply(event("pull", tag = "1.4.2", digest = INDEX, actor = "hub-bot"))
            events.apply(event("pull", digest = ARM64, actor = "hub-bot"))
            assertEquals("1.4.2 1, latest 0", read(TAG_PULLS))
            assertEquals("1", read("$PULLS AND actor = 'hub-bot' AND unexpected = 'address'"))
            assertEquals("1", read(PULLS))
        }

    @Test
    fun `a pull by Trivy is expected only while its digest is checked, and for a minute after`() =
        hub {
            suspend fun trivy(at: String) =
                events.apply(event("pull", digest = ARM64, actor = "hub-bot", addr = INSIDE, agent = TRIVY_AGENT, at = "2026-11-12T$at"))
            write(CHECKING)
            trivy("02:59:00Z")
            trivy("03:00:00Z")
            write("UPDATE scans SET status = 'queued'")
            trivy("03:01:00Z")
            write("UPDATE scans SET status = 'done', scanned_at = '2026-11-12T03:02:00Z'")
            trivy("03:03:00Z")
            assertEquals("1", read(PULLS))
            trivy("03:03:01Z")
            write("UPDATE scans SET digest = '$AMD64', status = 'running'")
            trivy("03:04:00Z")
            assertEquals("3", read("$PULLS AND unexpected = 'timing'"))
        }

    @Test
    fun `a delete queues a sync, and only hub-bot's writes no row`() =
        hub {
            events.apply(event("delete", tag = "latest", actor = "hub-bot", addr = INSIDE, agent = HUB_AGENT, method = "DELETE"))
            assertEquals("0", read("SELECT COUNT(*) FROM activity"))
            events.apply(event("delete", digest = INDEX, method = "DELETE"))
            assertEquals("1", read("SELECT COUNT(*) FROM activity WHERE action = 'delete' AND tag IS NULL AND digest = '$INDEX'"))
            delay(3.seconds)
            assertEquals(setOf("team/app"), synced.toSet())
        }
}
