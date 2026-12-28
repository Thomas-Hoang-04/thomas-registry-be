package hub.sync

import hub.TestClock
import hub.db.Db
import hub.db.Migrations
import hub.db.connect
import hub.db.scalar
import hub.db.update
import hub.registry.RegistryClient
import hub.registry.registryHttp
import hub.testSigner
import kotlinx.coroutines.test.runTest
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.Connection
import java.time.Duration
import java.time.Instant
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

private val START = Instant.parse("2026-11-12T02:00:00Z")

private const val RUN_CONFIG =
    """{"entrypoint":["/app/server"],"cmd":["--port","8080"],"user":"app","workingDir":"/app","ports":["8080/tcp"],""" +
        """"env":["PATH=/usr/local/bin:/usr/bin","APP_HOME=/app"],"labels":{"org.opencontainers.image.source":"https://github.com/thomas/app"}}"""

class SyncTest {
    @TempDir
    lateinit var dir: Path

    private val clock = TestClock(START)
    private val registry = FakeRegistry()
    private lateinit var database: Database
    private lateinit var sync: SyncService

    @BeforeTest
    fun start() {
        database = connect(dir.resolve("hub.db").toString())
        Migrations.apply(database)
        val client = RegistryClient(registryHttp(registry.engine, "0.3.0"), "http://registry:5000", "hub-bot", testSigner)
        sync = SyncService(Db(database), client, clock)
    }

    private fun read(sql: String) = transaction(database) { (connection.connection as Connection).scalar(sql) }

    private fun <T> saved(value: SyncService.() -> T) = transaction(database) { sync.value() }

    private fun write(sql: String) = transaction(database) { (connection.connection as Connection).update(sql) }

    @Test
    fun `indexes a multi-arch image with its platforms, attestation and build steps`() =
        runTest {
            sync.run()
            assertEquals("2026-11-12T02:00:00Z", saved { lastSyncAt() })
            assertEquals("4", read("SELECT COUNT(*) FROM tags WHERE first_seen_at = '2026-11-12T02:00:00Z' AND pushed_by IS NULL"))
            assertEquals("3", read("SELECT COUNT(*) FROM repo_images WHERE pushed_by IS NULL AND pull_count = 0"))
            assertEquals("6", read("SELECT COUNT(*) FROM images"))
            assertEquals("image", read("SELECT kind FROM images WHERE digest = '$INDEX' AND created_at IS NULL"))
            assertEquals("2026-10-25T08:12:44Z", read("SELECT created_at FROM images WHERE digest = '$ARM64'"))
            assertEquals("arm64 v8", read("SELECT arch || ' ' || variant FROM image_platforms WHERE platform_digest = '$ARM64'"))
            assertEquals(
                ATTESTATION,
                read("SELECT platform_digest FROM image_platforms WHERE index_digest = '$INDEX' AND is_attestation = 1"),
            )
            val steps = "SELECT group_concat(position || ' ' || role || ' ' || coalesce(command, '-'), '; ') FROM manifest_blobs"
            assertEquals(
                "0 config -; 1 layer ADD alpine-minirootfs.tar.gz /; 2 layer COPY /build/app /app",
                read("$steps WHERE manifest_digest = '$ARM64'"),
            )
            assertEquals("3460829", read("SELECT SUM(size_bytes) FROM manifest_blobs WHERE manifest_digest = '$AMD64' AND role = 'layer'"))
        }

    @Test
    fun `a cosign signature is an artifact, and its config is never fetched`() =
        runTest {
            sync.run()
            assertEquals("artifact", read("SELECT kind FROM images WHERE digest = '$SIGNATURE'"))
            assertEquals("artifact", read("SELECT kind FROM images WHERE digest = '$ATTESTATION'"))
            assertEquals(false, "sha256:signature-config" in registry.fetched)
            assertEquals("3", read("SELECT COUNT(*) FROM manifest_blobs WHERE manifest_digest = '$SIGNATURE' AND command IS NULL"))
        }

    @Test
    fun `a second sync fetches nothing and keeps what it knew`() =
        runTest {
            sync.run()
            write("UPDATE tags SET pushed_by = 'thomas', pull_count = 7 WHERE repo = 'team/app' AND tag = '1.4.2'")
            registry.fetched.clear()
            clock.now = START + Duration.ofMinutes(15)
            sync.run()
            assertEquals(emptyList(), registry.fetched)
            assertEquals("2026-11-12T02:15:00Z", saved { lastSyncAt() })
            assertEquals("4", read("SELECT COUNT(*) FROM tags WHERE first_seen_at = '2026-11-12T02:00:00Z'"))
            assertEquals("thomas 7", read("SELECT pushed_by || ' ' || pull_count FROM tags WHERE repo = 'team/app' AND tag = '1.4.2'"))
        }

    @Test
    fun `a tag that moved with no push event is first seen again, with no owner`() =
        runTest {
            sync.run()
            write("UPDATE tags SET pushed_by = 'thomas', pushed_at = '2026-11-12T02:05:00Z', pull_count = 7 WHERE tag = 'latest'")
            registry.tags.getValue("team/app")["latest"] = SINGLE
            clock.now = START + Duration.ofMinutes(15)
            sync.run()
            val moved = "digest = '$SINGLE' AND first_seen_at = '2026-11-12T02:15:00Z' AND pushed_by IS NULL AND pushed_at IS NULL"
            assertEquals("7", read("SELECT pull_count FROM tags WHERE tag = 'latest' AND $moved"))
            assertEquals("3", read("SELECT COUNT(*) FROM repo_images WHERE repo = 'team/app'"))
        }

    @Test
    fun `a removed tag and a vanished repository lose their rows`() =
        runTest {
            sync.run()
            registry.tags.getValue("team/app").remove("sha256-1111.sig")
            registry.tags.remove("team/tool")
            sync.run()
            assertEquals("1.4.2,latest", read("SELECT group_concat(tag) FROM (SELECT tag FROM tags ORDER BY tag)"))
            assertEquals("team/app $INDEX", read("SELECT group_concat(repo || ' ' || digest) FROM repo_images"))
            assertEquals("6", read("SELECT COUNT(*) FROM images"))
        }

    @Test
    fun `an unreachable registry leaves the index as it was and marks it stale`() =
        runTest {
            sync.run()
            registry.up = false
            clock.now = START + Duration.ofMinutes(15)
            sync.run()
            assertEquals(true, saved { stale() })
            assertEquals("2026-11-12T02:00:00Z", saved { lastSyncAt() })
            assertEquals("4", read("SELECT COUNT(*) FROM tags"))
            registry.up = true
            sync.run()
            assertEquals(false, saved { stale() })
            assertEquals("2026-11-12T02:15:00Z", saved { lastSyncAt() })
        }

    @Test
    fun `a repository sync indexes that repository and no other`() =
        runTest {
            sync.repo("team/tool")
            assertEquals("team/tool 0.9.0", read("SELECT group_concat(repo || ' ' || tag) FROM tags"))
            assertEquals("1", read("SELECT COUNT(*) FROM images"))
            assertEquals(null, saved { lastSyncAt() })
            registry.tags.getValue("team/tool").clear()
            sync.repo("team/tool")
            assertEquals("0", read("SELECT COUNT(*) FROM tags"))
            assertEquals("0", read("SELECT COUNT(*) FROM repo_images"))
        }

    @Test
    fun `an image keeps its platform, start command, user, folder, ports, environment and labels`() =
        runTest {
            sync.run()
            assertEquals("linux arm64", read("SELECT os || ' ' || arch FROM images WHERE digest = '$SINGLE' AND variant IS NULL"))
            assertEquals(RUN_CONFIG, read("SELECT config FROM images WHERE digest = '$ARM64'"))
            assertEquals("3", read("SELECT COUNT(*) FROM images WHERE config IS NULL"))
        }
}
