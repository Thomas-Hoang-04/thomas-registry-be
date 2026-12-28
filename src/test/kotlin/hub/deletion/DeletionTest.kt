package hub.deletion

import hub.SharedLock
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
import hub.sync.FakeRegistry
import hub.sync.INDEX
import hub.sync.SyncService
import hub.testSigner
import io.ktor.client.HttpClient
import io.ktor.client.request.delete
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
    UPDATE tags SET pushed_by = 'minh', pushed_at = '2026-11-12T03:00:00Z' WHERE repo = 'team/app' AND tag = '1.4.2';
    UPDATE tags SET pushed_by = 'thomas', pushed_at = '2026-11-12T04:00:00Z' WHERE repo = 'team/app' AND tag = 'latest';
    UPDATE repo_images SET pushed_by = 'minh', pushed_at = '2026-11-12T03:00:00Z' WHERE repo = 'team/app' AND digest = '$INDEX';
    """
private const val NOT_OWNER = """{"code":"not_owner","message":"Only its owner or an admin can delete this"}"""
private const val CHANGED = """{"code":"tags_changed","message":"The tags on this image changed","tags":["latest","1.4.2"]}"""
private const val UNAVAILABLE = """{"code":"registry_unavailable","message":"The registry is unavailable"}"""

class DeletionTest {
    @TempDir
    lateinit var dir: Path

    private lateinit var database: Database
    private lateinit var registry: FakeRegistry

    private fun appTags() = registry.tags["team/app"]!!.keys.joinToString(",")

    private fun sql(query: String): String = transaction(database) { (connection.connection as Connection).scalar(query) }

    private fun hub(test: suspend ApplicationTestBuilder.() -> Unit) =
        testApplication {
            database = connect(dir.resolve("hub.db").toString())
            Migrations.apply(database)
            skipTwoStepSetup(database)
            val db = Db(database)
            registry = FakeRegistry()
            val client = RegistryClient(registryHttp(registry.engine, "0.6.0"), "http://registry:5000", "hub-bot", testSigner)
            val clock = TestClock(Instant.parse("2026-11-12T05:00:00Z"))
            SyncService(db, client, clock).run()
            transaction(database) { (connection.connection as Connection).update(OWNERS) }
            val auth = AuthService(db, htpasswdOf(dir, "thomas", "minh"), setOf("thomas"), setOf("hub-bot"), "registry.example.com", clock)
            application {
                plugins(HUB_ORIGIN)
                authPlugins(SIGN_KEY, ENCRYPT_KEY, auth)
                routing {
                    authRoutes(auth)
                    deletionRoutes(DeletionService(db, client, clock, SharedLock(dir.resolve("deletions.lock"))))
                }
            }
            test()
        }

    private suspend fun HttpClient.signIn(username: String): String =
        post("/api/auth/login") {
            header(HttpHeaders.Origin, HUB_ORIGIN)
            contentType(ContentType.Application.Json)
            setBody("""{"username":"$username","password":"right"}""")
        }.headers[HttpHeaders.SetCookie]!!.substringBefore(";")

    private suspend fun HttpClient.send(
        path: String,
        cookie: String,
    ): HttpResponse =
        delete(path) {
            header(HttpHeaders.Cookie, cookie)
            header(HttpHeaders.Origin, HUB_ORIGIN)
        }

    @Test
    fun `a member removes a tag they pushed, and not one they didn't`() =
        hub {
            val minh = client.signIn("minh")
            val theirs = client.send("/api/tags/team/app?tag=latest", minh)
            assertEquals("403 $NOT_OWNER", "${theirs.status.value} ${theirs.bodyAsText()}")
            assertEquals(HttpStatusCode.NotFound, client.send("/api/tags/team/app?tag=9.9.9", minh).status)
            assertEquals(HttpStatusCode.BadRequest, client.send("/api/tags/team/app", minh).status)
            assertEquals(HttpStatusCode.NoContent, client.send("/api/tags/team/app?tag=1.4.2", minh).status)
            assertEquals("latest,sha256-1111.sig", appTags())
            assertEquals(
                "latest,sha256-1111.sig",
                sql("SELECT group_concat(tag) FROM (SELECT tag FROM tags WHERE repo = 'team/app' ORDER BY tag)"),
            )
            assertEquals("minh 1.4.2 $INDEX", sql("SELECT actor || ' ' || tag || ' ' || digest FROM activity WHERE action = 'remove_tag'"))
        }

    @Test
    fun `an image delete checks its tags, then its owner, then removes every tag on it`() =
        hub {
            val minh = client.signIn("minh")
            val stale = client.send("/api/images/team/app?digest=$INDEX&expect=1.4.2", minh)
            val changed = stale.bodyAsText()
            assertEquals("409 $CHANGED", "${stale.status.value} $changed")
            contract("tags-changed", changed)
            assertEquals(NOT_OWNER, client.send("/api/images/team/app?digest=$INDEX&expect=latest,1.4.2", minh).bodyAsText())
            val thomas = client.signIn("thomas")
            assertEquals(HttpStatusCode.NoContent, client.send("/api/images/team/app?digest=$INDEX&expect=1.4.2,latest", thomas).status)
            assertEquals("sha256-1111.sig", appTags())
            assertEquals("sha256-1111.sig", sql("SELECT group_concat(tag) FROM tags WHERE repo = 'team/app'"))
            assertEquals("thomas $INDEX", sql("SELECT actor || ' ' || digest FROM activity WHERE action = 'delete_image' AND tag IS NULL"))
        }

    @Test
    fun `a delete while the registry is down answers 503 and changes nothing`() =
        hub {
            val thomas = client.signIn("thomas")
            registry.up = false
            assertEquals(UNAVAILABLE, client.send("/api/tags/team/app?tag=latest", thomas).bodyAsText())
            assertEquals(
                "3 0",
                sql(
                    "SELECT (SELECT COUNT(*) FROM tags WHERE repo = 'team/app') || ' ' || " +
                        "(SELECT COUNT(*) FROM activity WHERE action = 'remove_tag')",
                ),
            )
        }
}
