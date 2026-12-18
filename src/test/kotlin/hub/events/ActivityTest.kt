package hub.events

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
import hub.sync.FakeRegistry
import hub.sync.INDEX
import hub.sync.SINGLE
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
private const val CRANE = "crane/v0.20.2 go-containerregistry/v0.20.2"
private const val SEED =
    """
    INSERT INTO activity (at, source, action, repo, tag, digest, actor, user_agent, method, unexpected) VALUES
        ('2026-11-12T03:00:00Z', 'registry', 'push', 'team/app', '1.4.2', '$INDEX', 'minh', '$DOCKER_AGENT', 'PUT', NULL),
        ('2026-11-12T03:30:00Z', 'registry', 'pull', 'team/app', NULL, '$INDEX', 'hub-bot', 'curl/8.9.1', 'GET', 'client'),
        ('2026-11-12T04:00:00Z', 'hub', 'remove_tag', 'team/app', '1.0', '$INDEX', 'thomas', NULL, NULL, NULL),
        ('2026-11-12T04:30:00Z', 'hub', 'delete_image', 'team/tool', NULL, 'sha256:9999', 'thomas', NULL, NULL, NULL),
        ('2026-11-12T05:00:00Z', 'hub', 'add_account', NULL, NULL, NULL, 'thomas', NULL, NULL, NULL),
        ('2026-11-12T05:00:00Z', 'registry', 'pull', 'team/tool', '0.9.0', '$SINGLE', '', '$CRANE', 'HEAD', NULL);
    """
private const val MANY =
    """
    WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 55)
    INSERT INTO activity (at, source, action, repo, tag, digest, actor, user_agent, method)
    SELECT '2026-11-12T06:00:00Z', 'registry', 'push', 'team/app', 'latest', '$INDEX', 'thomas', '$DOCKER_AGENT', 'PUT' FROM n;
    """

class ActivityTest {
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
            val registry = RegistryClient(registryHttp(FakeRegistry().engine, "0.6.0"), "http://registry:5000", "hub-bot", testSigner)
            val clock = TestClock(Instant.parse("2026-11-12T07:00:00Z"))
            SyncService(db, registry, clock).run()
            val auth = AuthService(db, htpasswdOf(dir, "thomas", "minh"), setOf("thomas"), setOf("hub-bot"), "registry.example.com", clock)
            application {
                plugins(HUB_ORIGIN)
                authPlugins(SIGN_KEY, ENCRYPT_KEY, auth)
                routing {
                    authRoutes(auth)
                    activityRoutes(ActivityService(db))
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

    private suspend fun HttpClient.read(
        path: String,
        cookie: String,
    ): HttpResponse = get(path) { header(HttpHeaders.Cookie, cookie) }

    private suspend fun HttpClient.page(
        path: String,
        cookie: String,
    ): ActivityPage = Json.decodeFromString(read(path, cookie).bodyAsText())

    @Test
    fun `an admin sees every row newest first, with its tool, its tag's state and who pulled`() =
        hub {
            write(SEED)
            val body = client.read("/api/activity", client.signIn("thomas")).bodyAsText()
            contract("activity", body)
            val page = Json.decodeFromString<ActivityPage>(body)
            assertEquals("pull delete delete pull push", page.items.joinToString(" ") { it.action })
            assertEquals(
                listOf(ToolClient("crane 0.20"), HubClient, HubClient, ToolClient("curl 8.9"), ToolClient("docker 27.3 · linux/arm64")),
                page.items.map { it.client },
            )
            assertEquals("true false false true true", page.items.joinToString(" ") { "${it.tagExists}" })
            assertEquals("null thomas thomas hub-bot minh", page.items.joinToString(" ") { "${it.actor}" })
            assertEquals("null null null client null", page.items.joinToString(" ") { "${it.unexpected}" })
            assertEquals(null, page.next)
        }

    @Test
    fun `a member sees no puller and no reason`() =
        hub {
            write(SEED)
            val page = client.page("/api/activity", client.signIn("minh"))
            assertEquals("null thomas thomas null minh", page.items.joinToString(" ") { "${it.actor}" })
            assertEquals(true, page.items.all { it.unexpected == null })
        }

    @Test
    fun `the filters pick deletes, part of a name, one repository, or one tag`() =
        hub {
            write(SEED)
            val thomas = client.signIn("thomas")
            assertEquals("team/tool team/app", client.page("/api/activity?action=delete", thomas).items.joinToString(" ") { it.repo })
            assertEquals(2, client.page("/api/activity?q=TOOL", thomas).items.size)
            assertEquals(3, client.page("/api/activity?repo=team/app", thomas).items.size)
            assertEquals(0, client.page("/api/activity?repo=team", thomas).items.size)
            assertEquals(1, client.page("/api/activity?action=push&repo=team/app", thomas).items.size)
            val tagged = "/api/activity?repo=team/app&tag="
            assertEquals(listOf(null, "1.4.2"), client.page("${tagged}1.4.2", thomas).items.map { it.tag })
            assertEquals(listOf("push"), client.page("${tagged}1.4.2&action=push", thomas).items.map { it.action })
            assertEquals(listOf("1.0"), client.page("${tagged}1.0", thomas).items.map { it.tag })
            assertEquals(HttpStatusCode.BadRequest, client.read("/api/activity?action=sign_in", thomas).status)
        }

    @Test
    fun `pages of 50 follow the cursor to the end`() =
        hub {
            write(MANY)
            val thomas = client.signIn("thomas")
            val first = client.page("/api/activity", thomas)
            assertEquals("50 55 6", "${first.items.size} ${first.items.first().id} ${first.items.last().id}")
            val second = client.page("/api/activity?before=${first.next}", thomas)
            assertEquals("5 5 1 null", "${second.items.size} ${second.items.first().id} ${second.items.last().id} ${second.next}")
            assertEquals(HttpStatusCode.BadRequest, client.read("/api/activity?before=not-a-cursor", thomas).status)
        }
}
