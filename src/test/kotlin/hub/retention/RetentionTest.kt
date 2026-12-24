package hub.retention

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
import hub.skipTwoStepSetup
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
private const val RULES = "/api/retention"
private const val PREVIEW = "/api/retention-preview"
private const val SEED =
    """
    INSERT INTO images (digest, media_type, kind) VALUES ('sha256:a', 'manifest', 'image'), ('sha256:s', 'manifest', 'artifact');
    INSERT INTO tags (repo, tag, digest, first_seen_at, pushed_at) VALUES
      ('team/app', '1', 'sha256:a', '2026-10-01T00:00:00Z', '2026-10-01T00:00:00Z'),
      ('team/app', '2', 'sha256:a', '2026-10-02T00:00:00Z', '2026-10-02T00:00:00Z'),
      ('team/app', '3', 'sha256:a', '2026-11-10T00:00:00Z', '2026-11-10T00:00:00Z'),
      ('team/app', 'sha256-a.sig', 'sha256:s', '2026-09-01T00:00:00Z', NULL),
      ('team/tool', 'old', 'sha256:a', '2026-09-01T00:00:00Z', NULL),
      ('team/tool', 'v1', 'sha256:a', '2026-09-02T00:00:00Z', '2026-09-02T00:00:00Z'),
      ('team/tool', 'new', 'sha256:a', '2026-11-10T00:00:00Z', '2026-11-10T00:00:00Z');
    """
private const val DEFAULT =
    """"default":{"mode":"preview","keepNewest":10,"olderThanDays":30,"protect":["latest","v*"],"updatedBy":null,"updatedAt":null}"""
private const val APP_RULE = """{"mode":"live","keepNewest":1,"olderThanDays":null,"protect":[]}"""
private const val FIRST_RULE = """{"mode":"preview","keepNewest":5,"olderThanDays":7,"protect":["v*"]}"""
private const val BAD_REQUEST = """400 {"code":"bad_request","message":"Bad request"}"""
private const val NOT_ADMIN = """403 {"code":"not_admin","message":"Admins only"}"""
private val START = Instant.parse("2026-11-11T02:00:00Z")

class RetentionTest {
    @TempDir
    lateinit var dir: Path

    private var runs = 0

    private fun hub(test: suspend ApplicationTestBuilder.() -> Unit) =
        testApplication {
            val database: Database = connect(dir.resolve("hub.db").toString())
            Migrations.apply(database)
            skipTwoStepSetup(database)
            transaction(database) { (connection.connection as Connection).update(SEED) }
            val db = Db(database)
            val clock = TestClock(START)
            val auth = AuthService(db, htpasswdOf(dir, "thomas", "minh"), setOf("thomas"), setOf("hub-bot"), "registry.example.com", clock)
            application {
                plugins(HUB_ORIGIN)
                authPlugins(SIGN_KEY, ENCRYPT_KEY, auth)
                routing {
                    authRoutes(auth)
                    retentionRoutes(RetentionService(db, clock))
                    retentionRunRoutes { runs++ }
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

    @Test
    fun `an admin saves a repository's rule twice, sees the last one beside the default, and removes it, while the default stays`() =
        hub {
            val thomas = client.signIn("thomas")
            assertEquals("""{$DEFAULT,"repos":[]}""", client.send(HttpMethod.Get, RULES, thomas).bodyAsText())
            assertEquals(204, client.send(HttpMethod.Put, "$RULES/team/app/", thomas, FIRST_RULE).status.value)
            assertEquals(204, client.send(HttpMethod.Put, "$RULES/team/app", thomas, APP_RULE).status.value)
            val rules = client.send(HttpMethod.Get, RULES, thomas).bodyAsText()
            contract("retention", rules)
            assertEquals(
                """{$DEFAULT,"repos":[{"name":"team/app","mode":"live","keepNewest":1,"olderThanDays":null,"protect":[],""" +
                    """"updatedBy":"thomas","updatedAt":"2026-11-11T02:00:00Z"}]}""",
                rules,
            )
            assertEquals(204, client.send(HttpMethod.Delete, "$RULES/team/app", thomas).status.value)
            assertEquals(204, client.send(HttpMethod.Delete, "$RULES/_default", thomas).status.value)
            assertEquals("""{$DEFAULT,"repos":[]}""", client.send(HttpMethod.Get, RULES, thomas).bodyAsText())
        }

    @Test
    fun `a member can't read or change rules, and a rule outside the limits or with no name is refused`() =
        hub {
            val minh = client.signIn("minh")
            val thomas = client.signIn("thomas")
            val refused =
                listOf(
                    client.send(HttpMethod.Get, RULES, minh),
                    client.send(HttpMethod.Put, "$RULES/team/app", minh, APP_RULE),
                    client.send(HttpMethod.Delete, "$RULES/team/app", minh),
                    client.send(HttpMethod.Post, "$PREVIEW/_default", minh, APP_RULE),
                )
            assertEquals(List(4) { NOT_ADMIN }, refused.map { "${it.status.value} ${it.bodyAsText()}" })
            val bad =
                listOf(
                    """{"mode":"sometimes","keepNewest":1,"olderThanDays":null,"protect":[]}""",
                    """{"mode":"live","keepNewest":-1,"olderThanDays":null,"protect":[]}""",
                    """{"mode":"live","keepNewest":1,"olderThanDays":0,"protect":[]}""",
                ).flatMap { body ->
                    listOf("team/app", "_default").flatMap { name ->
                        listOf(
                            client.send(HttpMethod.Put, "$RULES/$name", thomas, body),
                            client.send(HttpMethod.Post, "$PREVIEW/$name", thomas, body),
                        )
                    }
                }
            val nameless =
                listOf("", "/", "//").flatMap { end ->
                    listOf(
                        client.send(HttpMethod.Put, "$RULES$end", thomas, APP_RULE),
                        client.send(HttpMethod.Delete, "$RULES$end", thomas),
                        client.send(HttpMethod.Post, "$PREVIEW$end", thomas, APP_RULE),
                    )
                }
            assertEquals(List(21) { BAD_REQUEST }, (bad + nameless).map { "${it.status.value} ${it.bodyAsText()}" })
            assertEquals("""{$DEFAULT,"repos":[]}""", client.send(HttpMethod.Get, RULES, thomas).bodyAsText())
        }

    @Test
    fun `the general preview judges each repository by its own rule or the body, and a repository's by the body`() =
        hub {
            val thomas = client.signIn("thomas")
            client.send(HttpMethod.Put, "$RULES/team/app", thomas, APP_RULE)
            val general = """{"mode":"preview","keepNewest":1,"olderThanDays":30,"protect":["v*"]}"""
            val all = client.send(HttpMethod.Post, "$PREVIEW/_default", thomas, general).bodyAsText()
            contract("retention-preview", all)
            assertEquals(
                """[{"repo":"team/app","tag":"1","pushedAt":"2026-10-01T00:00:00Z","approximate":false,"rule":"custom"},""" +
                    """{"repo":"team/app","tag":"2","pushedAt":"2026-10-02T00:00:00Z","approximate":false,"rule":"custom"},""" +
                    """{"repo":"team/tool","tag":"old","pushedAt":"2026-09-01T00:00:00Z","approximate":true,"rule":"general"}]""",
                all,
            )
            val tool = """{"mode":"preview","keepNewest":0,"olderThanDays":null,"protect":[]}"""
            assertEquals(
                """[{"repo":"team/tool","tag":"old","pushedAt":"2026-09-01T00:00:00Z","approximate":true,"rule":"custom"},""" +
                    """{"repo":"team/tool","tag":"v1","pushedAt":"2026-09-02T00:00:00Z","approximate":false,"rule":"custom"}]""",
                client.send(HttpMethod.Post, "$PREVIEW/team/tool", thomas, tool).bodyAsText(),
            )
        }

    @Test
    fun `an admin starts a run, and a member can't`() =
        hub {
            assertEquals(202, client.send(HttpMethod.Post, "/api/system/retention-run", client.signIn("thomas")).status.value)
            assertEquals(403, client.send(HttpMethod.Post, "/api/system/retention-run", client.signIn("minh")).status.value)
            assertEquals(1, runs)
        }
}
