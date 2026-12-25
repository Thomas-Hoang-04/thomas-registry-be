package hub.scanning

import hub.TestClock
import hub.auth.AuthService
import hub.auth.authPlugins
import hub.auth.authRoutes
import hub.contract
import hub.db.Db
import hub.db.Migrations
import hub.db.connect
import hub.db.scalar
import hub.db.update
import hub.htpasswdOf
import hub.http.plugins
import hub.registry.RegistryClient
import hub.registry.registryHttp
import hub.skipTwoStepSetup
import hub.sync.AMD64
import hub.sync.ARM64
import hub.sync.FakeRegistry
import hub.sync.INDEX
import hub.sync.SINGLE
import hub.sync.SyncService
import hub.testSigner
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.Connection
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals

private const val HUB_ORIGIN = "https://hub.example.com"
private const val SIGN_KEY = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
private const val ENCRYPT_KEY = "000102030405060708090a0b0c0d0e0f"
private const val PUSHES =
    """
    UPDATE tags SET pushed_by = 'thomas', pushed_at = '2026-11-12T03:00:00Z' WHERE tag = '1.4.2';
    UPDATE tags SET pushed_by = 'thomas', pushed_at = '2026-11-12T04:00:00Z' WHERE tag = 'latest';
    UPDATE repo_images SET pushed_by = 'minh' WHERE digest = '$INDEX';
    INSERT INTO image_platforms (index_digest, platform_digest) VALUES ('$INDEX', 'sha256:7777');
    """
private const val NOT_CHECKED = """{"status":"none","scannedAt":null,"dbUpdatedAt":null,"counts":null,"error":null,"findings":[]}"""
private const val ASKED =
    "SELECT coalesce(group_concat(digest || ' ' || reason || ' ' || coalesce(requested_by, '-'), ', '), '') " +
        "FROM (SELECT * FROM scans WHERE status = 'queued' ORDER BY digest)"
private val DATABASE = ServerStatus(true, "2026-11-12T00:31:15Z")
private val SEMVER = Finding("CVE-2022-25883", "semver", "7.3.7", "app/package.json", "high")
private val LIBFETCH =
    Finding(
        id = "CVE-2021-36159",
        pkg = "apk-tools",
        installed = "2.10.6-r0",
        path = "",
        severity = "critical",
        fixed = "2.10.7-r0",
        status = "fixed",
        title = "libfetch: an out of boundary read",
        description = "libfetch before 2021-07-26",
        url = "https://avd.aquasec.com/nvd/cve-2021-36159",
        publishedAt = "2021-08-03T14:15:08Z",
        cvssScore = 9.1,
        cvssVector = "CVSS:3.1/AV:N/AC:L/PR:N/UI:N/S:U/C:H/I:N/A:H",
    )
private val FOUND = Checked(listOf(SEMVER, SEMVER.copy(path = "npm/package.json"), SEMVER.copy(pkg = "glob", fixed = "8.0.0"), LIBFETCH))

class ScanTest {
    @TempDir
    lateinit var dir: Path

    private val clock = TestClock(Instant.parse("2026-11-12T05:00:00Z"))
    private val outcomes = mutableMapOf(AMD64 to FOUND, ARM64 to Failed("timeout"))
    private var server = DATABASE
    private lateinit var database: Database
    private lateinit var queue: ScanQueue
    private lateinit var worker: ScanWorker

    private fun read(
        @Suppress("SameParameterValue") sql: String,
    ) = transaction(database) { (connection.connection as Connection).scalar(sql) }

    private fun hub(test: suspend ApplicationTestBuilder.() -> Unit) =
        testApplication {
            database = connect(dir.resolve("hub.db").toString())
            Migrations.apply(database)
            skipTwoStepSetup(database)
            val db = Db(database)
            val registry = RegistryClient(registryHttp(FakeRegistry().engine, "0.9.0"), "http://registry:5000", "hub-bot", testSigner)
            SyncService(db, registry, clock).run()
            transaction(database) { (connection.connection as Connection).update(PUSHES) }
            queue = ScanQueue(db, clock, ZoneOffset.UTC, LocalTime.of(4, 0))
            worker =
                ScanWorker(queue, { server }) { _, digest ->
                    clock.now = clock.now.plusSeconds(48)
                    outcomes[digest] ?: Checked(emptyList())
                }
            val auth =
                AuthService(db, htpasswdOf(dir, "thomas", "minh", "kim"), setOf("thomas"), setOf("hub-bot"), "registry.example.com", clock)
            application {
                plugins(HUB_ORIGIN)
                authPlugins(SIGN_KEY, ENCRYPT_KEY, auth)
                routing {
                    authRoutes(auth)
                    scanRoutes(ScanService(db, queue) { server })
                }
            }
            test()
        }

    private suspend fun HttpClient.signIn(username: String): String =
        send(HttpMethod.Post, "/api/auth/login", "", """{"username":"$username","password":"right"}""")
            .headers[HttpHeaders.SetCookie]!!
            .substringBefore(";")

    private suspend fun HttpClient.send(
        method: HttpMethod,
        path: String,
        cookie: String,
        body: String = "",
    ): HttpResponse =
        request(path) {
            this.method = method
            header(HttpHeaders.Origin, HUB_ORIGIN)
            header(HttpHeaders.Cookie, cookie)
            contentType(ContentType.Application.Json)
            setBody(body)
        }

    private suspend fun HttpClient.scan(
        query: String,
        cookie: String,
    ) = send(HttpMethod.Get, "/api/scans/$query", cookie)

    private suspend fun HttpClient.ask(
        query: String,
        cookie: String,
    ) = send(HttpMethod.Post, "/api/scans/$query", cookie).status.value

    private suspend fun HttpClient.status(cookie: String): ScannerStatus =
        Json.decodeFromString(send(HttpMethod.Get, "/api/scans", cookie).bodyAsText())

    @Test
    fun `a platform's check lists each issue once, the worst first, with every place it was found`() =
        hub {
            val minh = client.signIn("minh")
            assertEquals(NOT_CHECKED, client.scan("team/app?digest=$AMD64", minh).bodyAsText())
            queue.addNew()
            worker.run()
            val body = client.scan("team/app?digest=$AMD64", minh).bodyAsText()
            contract("scan", body)
            val scan = Json.decodeFromString<Scan>(body)
            assertEquals(
                "done 2026-11-12T05:00:48Z ${Counts(1, 2, 0, 0)} null",
                "${scan.status} ${scan.scannedAt} ${scan.counts} ${scan.error}",
            )
            assertEquals(
                listOf("apk-tools []", "glob [app/package.json]", "semver [app/package.json, npm/package.json]"),
                scan.findings.map { "${it.pkg} ${it.paths}" },
            )
            assertEquals(DATABASE.dbUpdatedAt, scan.dbUpdatedAt)
            val worst = scan.findings.first()
            assertEquals("9.1 fixed 2021-08-03T14:15:08Z", "${worst.cvssScore} ${worst.fixStatus} ${worst.publishedAt}")
            assertEquals(null, scan.findings.last().cvssScore)
        }

    @Test
    fun `a failed check has its error and no counts, and a new one keeps the last result until it ends`() =
        hub {
            val thomas = client.signIn("thomas")
            queue.addNew()
            worker.run()
            val failed = """"scannedAt":"2026-11-12T05:01:36Z","dbUpdatedAt":null,"counts":null,"error":"timeout","findings":[]}"""
            assertEquals("""{"status":"failed",$failed""", client.scan("team/app?digest=$ARM64", thomas).bodyAsText())
            assertEquals(202, client.ask("team/app?digest=$ARM64", thomas))
            assertEquals("""{"status":"queued",$failed""", client.scan("team/app?digest=$ARM64", thomas).bodyAsText())
        }

    @Test
    fun `an unknown repository, digest or tag is not found, and no digest is a bad request`() =
        hub {
            val thomas = client.signIn("thomas")
            assertEquals(404, client.scan("team/nothing?digest=$AMD64", thomas).status.value)
            assertEquals(404, client.scan("team/tool?digest=$AMD64", thomas).status.value)
            assertEquals(404, client.ask("team/app?tag=9.9.9", thomas))
            assertEquals(404, client.ask("team/app?tag=sha256-1111.sig", thomas))
            assertEquals(400, client.scan("team/app", thomas).status.value)
            assertEquals(400, client.ask("team/app", thomas))
            assertEquals(400, client.ask("team/app?digest=$AMD64&tag=latest", thomas))
        }

    @Test
    fun `the image's owner and an admin ask for a check, of one platform or of a whole tag`() =
        hub {
            val minh = client.signIn("minh")
            assertEquals(403, client.ask("team/tool?tag=0.9.0", minh))
            assertEquals(403, client.ask("team/app?digest=$ARM64", client.signIn("kim")))
            assertEquals("", read(ASKED))
            assertEquals(202, client.ask("team/app?digest=$ARM64", minh))
            assertEquals("$ARM64 manual minh", read(ASKED))
            assertEquals(202, client.ask("team/app?tag=latest", client.signIn("thomas")))
            assertEquals("$AMD64 manual thomas, $ARM64 manual minh", read(ASKED))
            worker.run()
            queue.addNight()
            assertEquals("$AMD64 nightly -, $ARM64 nightly -, $SINGLE nightly -", read(ASKED))
        }

    @Test
    fun `the status page shows the scanner, the coverage, the queue and the last checks`() =
        hub {
            val thomas = client.signIn("thomas")
            queue.addNew()
            worker.run()
            client.ask("team/tool?tag=0.9.0", thomas)
            val body = client.send(HttpMethod.Get, "/api/scans", thomas).bodyAsText()
            contract("scans", body)
            val status = Json.decodeFromString<ScannerStatus>(body)
            assertEquals("up 2026-11-12T00:31:15Z ${Coverage(2, 3)}", "${status.scanner} ${status.dbUpdatedAt} ${status.images}")
            val arm64 = CheckPlatform("linux", "arm64", "v8")
            assertEquals(
                listOf(QueuedCheck("team/tool:0.9.0", SINGLE, arm64.copy(variant = null), "manual", "thomas", "queued")),
                status.queue,
            )
            assertEquals(
                listOf(
                    RecentCheck("team/app:latest", ARM64, arm64, null, 48_000, "2026-11-12T05:01:36Z", "timeout"),
                    RecentCheck(
                        "team/app:latest",
                        AMD64,
                        arm64.copy(arch = "amd64", variant = null),
                        Counts(1, 2, 0, 0),
                        48_000,
                        "2026-11-12T05:00:48Z",
                        null,
                    ),
                ),
                status.recent,
            )
            server = ServerStatus(false, null)
            assertEquals("down null", client.status(thomas).let { "${it.scanner} ${it.dbUpdatedAt}" })
            assertEquals(403, client.send(HttpMethod.Get, "/api/scans", client.signIn("minh")).status.value)
        }
}
