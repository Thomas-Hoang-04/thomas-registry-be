package hub.tokens

import hub.TestClock
import hub.auth.AuthService
import hub.auth.PasswordService
import hub.auth.authPlugins
import hub.auth.authRoutes
import hub.auth.passwordRoutes
import hub.auth.sessionHash
import hub.contract
import hub.db.Db
import hub.db.Migrations
import hub.db.connect
import hub.db.scalar
import hub.htpasswdOf
import hub.http.plugins
import hub.testSigner
import io.ktor.client.HttpClient
import io.ktor.client.request.basicAuth
import io.ktor.client.request.get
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
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

private const val HUB_ORIGIN = "https://hub.example.com"
private const val SIGN_KEY = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
private const val ENCRYPT_KEY = "000102030405060708090a0b0c0d0e0f"
private const val TOKENS = "/api/tokens"
private const val ADDR = "203.0.113.7"
private const val WORKSTATION = """{"name":"Workstation","scope":"write","expiresInDays":90}"""
private const val JETSON = """{"name":"Jetson","scope":"read","expiresInDays":null}"""
private const val INVALID = """{"code":"token_name_invalid","message":"Use 1–64 characters"}"""
private const val TAKEN = """{"code":"token_name_taken","message":"You already have a token with this name"}"""
private const val BAD_REQUEST = """{"code":"bad_request","message":"Bad request"}"""
private const val PASSWORD_REQUIRED = """{"code":"password_required","message":"Enter your password first"}"""
private const val NOT_FOUND = """{"code":"not_found","message":"No such token"}"""
private val TOKEN = Regex("thub_[0-9A-Za-z]{40}")
private val START = Instant.parse("2026-12-27T02:00:00Z")

class AccessTokenTest {
    @TempDir
    lateinit var dir: Path

    private val clock = TestClock(START)
    private lateinit var database: Database

    private fun hub(test: suspend ApplicationTestBuilder.() -> Unit) =
        testApplication {
            database = connect(dir.resolve("hub.db").toString())
            Migrations.apply(database)
            val db = Db(database)
            val htpasswd = htpasswdOf(dir, "minh", "kim")
            val auth = AuthService(db, htpasswd, setOf("thomas"), setOf("hub-bot"), "registry.example.com", clock)
            val tokens = TokenService(db, htpasswd, testSigner, setOf("hub-bot"), "hub.example.com", clock)
            application {
                plugins(HUB_ORIGIN)
                authPlugins(SIGN_KEY, ENCRYPT_KEY, auth)
                routing {
                    authRoutes(auth)
                    passwordRoutes(PasswordService(db, htpasswd, clock))
                    accessTokenRoutes(AccessTokenService(db, clock))
                    tokenRoutes(tokens)
                }
            }
            test()
        }

    private suspend fun HttpClient.send(
        method: HttpMethod,
        path: String,
        cookie: String = "",
        body: String = "{}",
    ): HttpResponse =
        request(path) {
            this.method = method
            header(HttpHeaders.Origin, HUB_ORIGIN)
            header(HttpHeaders.Cookie, cookie)
            contentType(ContentType.Application.Json)
            setBody(body)
        }

    private suspend fun HttpClient.signIn(username: String): String =
        send(HttpMethod.Post, "/api/auth/login", body = """{"username":"$username","password":"right"}""")
            .headers[HttpHeaders.SetCookie]!!
            .substringBefore(";")

    private suspend fun HttpClient.create(
        cookie: String,
        body: String,
    ) = send(HttpMethod.Post, TOKENS, cookie, body)

    private suspend fun HttpClient.created(
        cookie: String,
        body: String,
    ) = Json.decodeFromString<CreatedToken>(create(cookie, body).bodyAsText())

    private suspend fun HttpClient.registryToken(
        username: String,
        secret: String,
    ): HttpResponse =
        get("/api/registry/token") {
            basicAuth(username, secret)
            header("X-Real-IP", ADDR)
        }

    private fun sql(query: String) = transaction(database) { (connection.connection as Connection).scalar(query) }

    @Test
    fun `a new token is shown once, kept as its hash, listed newest first, and opens the token endpoint`() =
        hub {
            val minh = client.signIn("minh")
            val jetson = client.created(minh, JETSON)
            clock.now = START + Duration.ofMinutes(1)
            val workstation = client.created(minh, WORKSTATION)
            assertEquals("Workstation", workstation.name)
            assertEquals(true, TOKEN.matches(workstation.token))
            assertEquals("1", sql("SELECT COUNT(*) FROM access_tokens WHERE token_hash = '${sessionHash(workstation.token)}'"))
            assertEquals(200, client.registryToken("minh", workstation.token).status.value)

            val list = client.send(HttpMethod.Get, TOKENS, minh).bodyAsText()
            contract("tokens", list)
            assertEquals(
                """[{"id":"${workstation.id}","name":"Workstation","scope":"write","createdAt":"2026-12-27T02:01:00Z",""" +
                    """"expiresAt":"2027-03-27T02:01:00Z","lastUsedAt":"2026-12-27T02:01:00Z","lastUsedAddr":"203.0.113.7"},""" +
                    """{"id":"${jetson.id}","name":"Jetson","scope":"read","createdAt":"2026-12-27T02:00:00Z","expiresAt":null,""" +
                    """"lastUsedAt":null,"lastUsedAddr":null}]""",
                list,
            )
        }

    @Test
    fun `a name takes 1 to 64 characters and must be new for you, scope takes its two values and expiry 1 to 365 days`() =
        hub {
            val minh = client.signIn("minh")
            val kim = client.signIn("kim")
            val invalid = listOf("", "x".repeat(65)).map { client.create(minh, """{"name":"$it","scope":"read","expiresInDays":30}""") }
            assertEquals(List(2) { INVALID }, invalid.map { it.bodyAsText() })

            val longest = """{"name":"${"x".repeat(64)}","scope":"read","expiresInDays":30}"""
            assertEquals(201, client.create(minh, longest).status.value)
            assertEquals(TAKEN, client.create(minh, longest).bodyAsText())
            assertEquals(201, client.create(kim, longest).status.value)

            val bad =
                listOf(
                    """{"name":"a","scope":"admin","expiresInDays":30}""",
                    """{"name":"a","scope":"read","expiresInDays":0}""",
                    """{"name":"a","scope":"read","expiresInDays":366}""",
                ).map { client.create(minh, it) }
            assertEquals(List(3) { BAD_REQUEST }, bad.map { it.bodyAsText() })
            assertEquals(201, client.create(minh, """{"name":"a","scope":"read","expiresInDays":7}""").status.value)
            assertEquals("3", sql("SELECT COUNT(*) FROM access_tokens"))
        }

    @Test
    fun `creating a token needs a password from the last five minutes, asked for after the name`() =
        hub {
            val minh = client.signIn("minh")
            clock.now = START + Duration.ofMinutes(5).plusSeconds(1)
            assertEquals(INVALID, client.create(minh, """{"name":"","scope":"read","expiresInDays":30}""").bodyAsText())
            val late = client.create(minh, WORKSTATION)
            assertEquals(403, late.status.value)
            assertEquals(PASSWORD_REQUIRED, late.bodyAsText())
            assertEquals("0", sql("SELECT COUNT(*) FROM access_tokens"))

            assertEquals(204, client.send(HttpMethod.Post, "/api/auth/confirm", minh, """{"password":"right"}""").status.value)
            assertEquals(201, client.create(minh, WORKSTATION).status.value)
        }

    @Test
    fun `an expired token stays listed, a revoked one stops at once, and another account's answers not_found`() =
        hub {
            val old = client.created(client.signIn("minh"), """{"name":"Jetson","scope":"read","expiresInDays":30}""")
            clock.now = START + Duration.ofDays(30)
            val minh = client.signIn("minh")
            val kim = client.signIn("kim")
            val live = client.created(minh, WORKSTATION)
            assertEquals(401, client.registryToken("minh", old.token).status.value)
            assertEquals(200, client.registryToken("minh", live.token).status.value)
            assertEquals(true, client.send(HttpMethod.Get, TOKENS, minh).bodyAsText().contains(old.id))

            val other = client.send(HttpMethod.Delete, "$TOKENS/${live.id}", kim)
            assertEquals(404, other.status.value)
            assertEquals(NOT_FOUND, other.bodyAsText())
            assertEquals(204, client.send(HttpMethod.Delete, "$TOKENS/${live.id}", minh).status.value)
            assertEquals(401, client.registryToken("minh", live.token).status.value)
            assertEquals(204, client.send(HttpMethod.Delete, "$TOKENS/${old.id}", minh).status.value)
            assertEquals("[]", client.send(HttpMethod.Get, TOKENS, minh).bodyAsText())
        }
}
