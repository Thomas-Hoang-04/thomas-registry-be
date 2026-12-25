package hub.scanning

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
import java.time.LocalTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals

private const val QUEUE =
    "SELECT coalesce(group_concat(digest || ' ' || status || ' ' || reason || ' ' || attempts, ', '), '') " +
        "FROM (SELECT * FROM scans ORDER BY digest)"
private const val TOOL = "SELECT status || ' ' || attempts || ' ' || coalesce(error, '-') FROM scans WHERE digest = '$SINGLE'"
private const val TOOL_TIMES = "SELECT queued_at || ' ' || started_at || ' ' || scanned_at FROM scans WHERE digest = '$SINGLE'"
private const val COPIES = "SELECT group_concat(pkg_path) FROM (SELECT pkg_path FROM scan_findings ORDER BY pkg_path)"
private val CLEAN = Checked(emptyList())
private val SEMVER = Finding("CVE-2022-25883", "semver", "7.3.7", "app/package.json", "high")

class ScanQueueTest {
    @TempDir
    lateinit var dir: Path

    private val clock = TestClock(Instant.parse("2026-11-11T02:00:00Z"))
    private val checked = mutableListOf<String>()
    private val outcomes = mutableListOf<Outcome>()
    private var up = true
    private var broken = false
    private lateinit var database: Database
    private lateinit var queue: ScanQueue
    private lateinit var worker: ScanWorker

    private fun read(sql: String) = transaction(database) { (connection.connection as Connection).scalar(sql) }

    private fun write(sql: String) = transaction(database) { (connection.connection as Connection).update(sql) }

    private fun at(time: String) {
        clock.now = Instant.parse(time)
    }

    private fun hub(test: suspend () -> Unit) =
        runBlocking {
            database = connect(dir.resolve("hub.db").toString())
            Migrations.apply(database)
            val db = Db(database)
            val client = RegistryClient(registryHttp(FakeRegistry().engine, "0.9.0"), "http://registry:5000", "hub-bot", testSigner)
            SyncService(db, client, clock).run()
            queue = ScanQueue(db, clock, ZoneId.of("Asia/Ho_Chi_Minh"), LocalTime.of(4, 0))
            worker =
                ScanWorker(queue, { ServerStatus(up, null) }) { repo, digest ->
                    checked += "$repo $digest"
                    check(!broken) { "Stream closed" }
                    outcomes.removeFirstOrNull() ?: CLEAN
                }
            test()
        }

    private suspend fun onlyTool(add: suspend () -> Unit) {
        add()
        write("DELETE FROM scans WHERE digest <> '$SINGLE'")
    }

    @Test
    fun `new images are queued once for each platform, without attestations and signatures`() =
        hub {
            queue.addNew()
            assertEquals("$AMD64 queued push 0, $ARM64 queued push 0, $SINGLE queued push 0", read(QUEUE))
            worker.run()
            assertEquals(listOf("team/app $AMD64", "team/app $ARM64", "team/tool $SINGLE"), checked)
            queue.addNew()
            assertEquals("$AMD64 done push 1, $ARM64 done push 1, $SINGLE done push 1", read(QUEUE))
        }

    @Test
    fun `the night queues every image again, and a missed night only what it missed`() =
        hub {
            queue.addNew()
            worker.run()
            at("2026-11-11T20:30:00Z")
            queue.addMissed()
            assertEquals("done 1 -", read(TOOL))
            at("2026-11-11T21:30:00Z")
            write("UPDATE scans SET queued_at = '2026-11-11T21:00:00Z' WHERE digest = '$AMD64'")
            write("DELETE FROM scans WHERE digest = '$ARM64'")
            queue.addMissed()
            assertEquals("$AMD64 done push 1, $ARM64 queued nightly 0, $SINGLE queued nightly 0", read(QUEUE))
            worker.run()
            queue.addNight()
            assertEquals("3", read("SELECT count(*) FROM scans WHERE status = 'queued' AND reason = 'nightly' AND attempts = 0"))
        }

    @Test
    fun `a check stores every copy once, and a failed one replaces them with its error`() =
        hub {
            onlyTool(queue::addNew)
            outcomes += Checked(listOf(SEMVER, SEMVER, SEMVER.copy(path = "npm/package.json")))
            at("2026-11-11T02:01:00Z")
            worker.run()
            assertEquals("app/package.json,npm/package.json", read(COPIES))
            assertEquals("2026-11-11T02:00:00Z 2026-11-11T02:01:00Z 2026-11-11T02:01:00Z", read(TOOL_TIMES))
            onlyTool(queue::addNight)
            outcomes += Failed("timeout")
            worker.run()
            assertEquals("failed 1 timeout", read(TOOL))
            assertEquals("0", read("SELECT count(*) FROM scan_findings"))
            queue.addNight()
            broken = true
            worker.run()
            assertEquals("failed 1 scan_error", read(TOOL))
        }

    @Test
    fun `a killed client is tried once more, then fails`() =
        hub {
            onlyTool(queue::addNew)
            outcomes += listOf(Interrupted("scan_error"), CLEAN)
            worker.run()
            assertEquals("done 2 -", read(TOOL))
            onlyTool(queue::addNight)
            outcomes += listOf(Interrupted("scan_error"), Interrupted("scan_error"))
            worker.run()
            assertEquals("failed 2 scan_error", read(TOOL))
        }

    @Test
    fun `the queue waits while the server is down, and goes on when it is back`() =
        hub {
            onlyTool(queue::addNew)
            up = false
            worker.run()
            assertEquals(emptyList(), checked)
            assertEquals("queued 0 -", read(TOOL))
            up = true
            worker.run()
            assertEquals("done 1 -", read(TOOL))
        }

    @Test
    fun `after a restart a running check keeps its place and first start, and fails the second time`() =
        hub {
            onlyTool(queue::addNew)
            queue.start(queue.next()!!)
            at("2026-11-11T02:05:00Z")
            queue.addNew()
            queue.resume()
            assertEquals("queued 1 -", read(TOOL))
            assertEquals(SINGLE, queue.next()!!.digest)
            queue.start(queue.next()!!)
            assertEquals("2026-11-11T02:00:00Z", read("SELECT started_at FROM scans WHERE digest = '$SINGLE'"))
            queue.resume()
            assertEquals("failed 2 scan_error", read(TOOL))
        }

    @Test
    fun `an image whose tags are gone waits, and never starts`() =
        hub {
            onlyTool(queue::addNew)
            write("DELETE FROM tags WHERE digest = '$SINGLE'")
            worker.run()
            assertEquals(emptyList(), checked)
        }
}
