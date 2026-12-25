package hub.catalog

import hub.TestClock
import hub.auth.AuthService
import hub.auth.authPlugins
import hub.auth.authRoutes
import hub.contract
import hub.db.Db
import hub.db.Migrations
import hub.db.connect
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
import hub.sync.SyncService
import hub.testSigner
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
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
import kotlin.test.Test
import kotlin.test.assertEquals

private const val HUB_ORIGIN = "https://hub.example.com"
private const val SIGN_KEY = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
private const val ENCRYPT_KEY = "000102030405060708090a0b0c0d0e0f"
private const val OWNERS =
    """
    UPDATE tags SET pushed_by = 'minh', pushed_at = '2026-11-12T03:00:00Z', pull_count = 3 WHERE repo = 'team/app' AND tag = '1.4.2';
    UPDATE tags SET pushed_by = 'thomas', pushed_at = '2026-11-12T04:00:00Z' WHERE repo = 'team/app' AND tag = 'latest';
    UPDATE repo_images SET pushed_by = 'minh', pushed_at = '2026-11-12T03:00:00Z', pull_count = 2 WHERE repo = 'team/app' AND digest = '$INDEX';
    INSERT INTO image_platforms (index_digest, platform_digest) VALUES ('$INDEX', 'sha256:7777');
    """
private const val REPOS_PAGE =
    """{"items":[{"name":"team/app","tagCount":3,"sizeBytes":13849204,"pullCount":5,"lastPushedAt":"2026-11-12T04:00:00Z",""" +
        """"lastPushedBy":"thomas"},{"name":"team/tool","tagCount":1,"sizeBytes":3462301,"pullCount":0,"lastPushedAt":null,""" +
        """"lastPushedBy":null}],"total":2,"stale":false}"""
private const val CHECKED =
    """
    INSERT INTO scans (digest, status, reason, queued_at, started_at, scanned_at, error, attempts) VALUES
        ('$AMD64', 'done', 'push', '2026-11-12T03:00:00Z', '2026-11-12T03:00:00Z', '2026-11-12T03:01:00Z', NULL, 1),
        ('$ARM64', 'done', 'push', '2026-11-12T03:00:00Z', '2026-11-12T03:01:00Z', '2026-11-12T03:02:00Z', NULL, 1);
    INSERT INTO scan_findings (digest, vuln_id, pkg_name, installed, pkg_path, severity) VALUES
        ('$AMD64', 'CVE-1', 'semver', '7.3.7', 'app/package.json', 'high'),
        ('$AMD64', 'CVE-1', 'semver', '7.3.7', 'npm/package.json', 'high'),
        ('$ARM64', 'CVE-2', 'openssl', '3.0.1', '', 'critical'),
        ('$ARM64', 'CVE-3', 'openssl', '3.0.1', '', 'low');
    """

class CatalogTest {
    @TempDir
    lateinit var dir: Path

    private lateinit var database: Database

    private fun write(sql: String) = transaction(database) { (connection.connection as Connection).update(sql) }

    private fun hub(test: suspend ApplicationTestBuilder.() -> Unit) =
        testApplication {
            database = connect(dir.resolve("hub.db").toString())
            Migrations.apply(database)
            skipTwoStepSetup(database)
            val db = Db(database)
            val registry = RegistryClient(registryHttp(FakeRegistry().engine, "0.3.0"), "http://registry:5000", "hub-bot", testSigner)
            val clock = TestClock(Instant.parse("2026-11-12T02:00:00Z"))
            SyncService(db, registry, clock).run()
            write(OWNERS)
            val auth =
                AuthService(db, htpasswdOf(dir, "thomas", "minh", "kim"), setOf("thomas"), setOf("hub-bot"), "registry.example.com", clock)
            application {
                plugins(HUB_ORIGIN)
                authPlugins(SIGN_KEY, ENCRYPT_KEY, auth)
                routing {
                    authRoutes(auth)
                    catalogRoutes(CatalogService(db) { false })
                }
            }
            test()
        }

    private suspend fun HttpClient.signIn(username: String): String =
        post("/api/auth/login") {
            header(HttpHeaders.Origin, HUB_ORIGIN)
            header(HttpHeaders.XForwardedProto, "https")
            contentType(ContentType.Application.Json)
            setBody("""{"username":"$username","password":"right"}""")
        }.headers[HttpHeaders.SetCookie]!!.substringBefore(";")

    private suspend fun HttpClient.names(
        path: String,
        cookie: String,
    ): String {
        val page = Json.decodeFromString<RepoPage>(read(path, cookie).bodyAsText())
        return page.items.joinToString(",") { it.name } + " ${page.total}"
    }

    private suspend fun HttpClient.flags(
        path: String,
        cookie: String,
    ): String =
        Json.decodeFromString<RepoDetail>(read(path, cookie).bodyAsText()).tags.joinToString(", ") {
            "${it.tag} ${it.canRemoveTag} ${it.canDeleteImage} ${it.canCheck}"
        }

    private suspend fun HttpClient.read(
        path: String,
        cookie: String,
    ): HttpResponse = get(path) { header(HttpHeaders.Cookie, cookie) }

    @Test
    fun `the list pages, searches and sorts repositories`() =
        hub {
            val thomas = client.signIn("thomas")
            val page = client.read("/api/repos", thomas).bodyAsText()
            assertEquals(REPOS_PAGE, page)
            contract("repos", page)
            assertEquals("team/tool 2", client.names("/api/repos?sort=name&size=1&page=2", thomas))
            assertEquals("team/tool 1", client.names("/api/repos?q=TOOL", thomas))
            assertEquals("team/app,team/tool 2", client.names("/api/repos?sort=size", thomas))
            assertEquals(" 0", client.names("/api/repos?q=nothing", thomas))
        }

    @Test
    fun `a repository lists its image tags newest push first, then its artifacts`() =
        hub {
            val body = client.read("/api/repos/team/app", client.signIn("thomas")).bodyAsText()
            contract("repo", body)
            val repo = Json.decodeFromString<RepoDetail>(body)
            assertEquals(
                "team/app 3 13849204 5 thomas",
                "${repo.name} ${repo.tagCount} ${repo.sizeBytes} ${repo.pullCount} ${repo.lastPushedBy}",
            )
            assertEquals("latest,1.4.2,sha256-1111.sig", repo.tags.joinToString(",") { it.tag })
            val latest = repo.tags.first()
            assertEquals(
                "amd64 $AMD64 3462301 none true, arm64 $ARM64 3462301 none true",
                latest.platforms.joinToString(", ") { "${it.arch} ${it.digest} ${it.sizeBytes} ${it.vulns.status} ${it.canCheck}" },
            )
            assertEquals(true, latest.canCheck)
            assertEquals(10386903, latest.sizeBytes)
            assertEquals(Vulns("none", 0, 0), latest.vulns)
            val signature = repo.tags.last()
            assertEquals(
                "artifact 0 true null false",
                "${signature.kind} ${signature.platforms.size} ${signature.approximate} ${signature.vulns} ${signature.canCheck}",
            )
        }

    @Test
    fun `a member removes the tags they pushed, deletes an image only when every tag on it is theirs, and checks the images they own`() =
        hub {
            write(
                "UPDATE tags SET pushed_by = 'minh' WHERE repo = 'team/tool'; UPDATE repo_images SET pushed_by = 'minh' WHERE repo = 'team/tool'",
            )
            val minh = client.signIn("minh")
            val app = "latest false false true, 1.4.2 true false true, sha256-1111.sig false false false"
            assertEquals(app, client.flags("/api/repos/team/app", minh))
            assertEquals("0.9.0 true true true", client.flags("/api/repos/team/tool", minh))
            assertEquals("0.9.0 true true true", client.flags("/api/repos/team/tool", client.signIn("thomas")))
            assertEquals("0.9.0 false false false", client.flags("/api/repos/team/tool", client.signIn("kim")))
        }

    @Test
    fun `a tag shows its worst platform's counts, failed before none before done`() =
        hub {
            val thomas = client.signIn("thomas")

            suspend fun latest() = Json.decodeFromString<RepoDetail>(client.read("/api/repos/team/app", thomas).bodyAsText()).tags.first()
            write(CHECKED)
            assertEquals(listOf(Vulns("done", 0, 1), Vulns("done", 1, 0)), latest().platforms.map { it.vulns })
            assertEquals(Vulns("done", 1, 0), latest().vulns)
            write("UPDATE scans SET status = 'queued'")
            assertEquals(Vulns("done", 1, 0), latest().vulns)
            write("DELETE FROM scans WHERE digest = '$AMD64'")
            assertEquals(Vulns("none", 1, 0), latest().vulns)
            write("UPDATE scans SET error = 'timeout'; DELETE FROM scan_findings")
            assertEquals(Vulns("failed", 0, 0), latest().vulns)
        }

    @Test
    fun `a bad page, size or sort is a bad request`() =
        hub {
            val thomas = client.signIn("thomas")
            for (query in listOf("size=101", "page=0", "sort=stars", "page=two")) {
                val response = client.read("/api/repos?$query", thomas)
                assertEquals(HttpStatusCode.BadRequest, response.status)
                assertEquals("""{"code":"bad_request","message":"Bad request"}""", response.bodyAsText())
            }
            assertEquals(HttpStatusCode.Unauthorized, client.get("/api/repos").status)
        }

    @Test
    fun `an unknown repository is not found`() =
        hub {
            val missing = client.read("/api/repos/team/nothing", client.signIn("thomas"))
            assertEquals(HttpStatusCode.NotFound, missing.status)
            assertEquals("""{"code":"not_found","message":"Not found"}""", missing.bodyAsText())
        }
}
