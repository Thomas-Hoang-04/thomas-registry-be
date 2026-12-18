package hub.auth

import hub.TestClock
import hub.contract
import hub.db.Db
import hub.db.Migrations
import hub.db.connect
import hub.db.scalar
import hub.db.update
import hub.http.ApiException
import hub.http.plugins
import hub.registry.RegistryClient
import hub.registry.registryHttp
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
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
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.Connection
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

private const val HUB_ORIGIN = "https://hub.example.com"
private const val SIGN_KEY = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
private const val ENCRYPT_KEY = "000102030405060708090a0b0c0d0e0f"
private const val RIGHT = "Basic dGhvbWFzOnJpZ2h0"
private val START = Instant.parse("2026-11-11T02:00:00Z")
private const val SYSTEM_ACCOUNT = """{"code":"system_account","message":"System accounts can't sign in to the hub"}"""

private const val ME =
    """{"username":"thomas","admin":true,"passkeyCount":0,"registryHost":"registry.example.com","mfaSetupRequired":true,"twoStep":false}"""

class AuthTest {
    @TempDir
    lateinit var dir: Path

    private val clock = TestClock(START)
    private lateinit var database: Database
    private lateinit var service: AuthService
    private var asked = 0

    private fun hub(test: suspend ApplicationTestBuilder.() -> Unit) =
        testApplication {
            database = connect(dir.resolve("hub.db").toString())
            Migrations.apply(database)
            val engine =
                MockEngine { request ->
                    asked++
                    val right = request.headers.getAll(HttpHeaders.Authorization) == listOf(RIGHT)
                    respond("{}", if (right) HttpStatusCode.OK else HttpStatusCode.Unauthorized)
                }
            val registry = RegistryClient(registryHttp(engine, "0.2.0"), "http://registry:5000", "hub-bot", "bot-password")
            service = AuthService(Db(database), registry, setOf("thomas"), setOf("hub-bot"), "registry.example.com", clock)
            application {
                plugins(HUB_ORIGIN)
                authPlugins(SIGN_KEY, ENCRYPT_KEY, service)
                routing { authRoutes(service) }
            }
            test()
        }

    private suspend fun HttpClient.login(
        password: String,
        forwardedFor: String = "203.0.113.7",
        username: String = "thomas",
    ): HttpResponse =
        post("/api/auth/login") {
            header(HttpHeaders.Origin, HUB_ORIGIN)
            header(HttpHeaders.XForwardedProto, "https")
            header(HttpHeaders.XForwardedFor, forwardedFor)
            header("X-Real-IP", "203.0.113.7")
            contentType(ContentType.Application.Json)
            setBody("""{"username":"$username","password":"$password"}""")
        }

    private fun HttpResponse.cookie() = headers[HttpHeaders.SetCookie]!!.substringBefore(";")

    private fun count(sql: String) = transaction(database) { (connection.connection as Connection).scalar(sql) }

    private fun write(sql: String) = transaction(database) { (connection.connection as Connection).update(sql) }

    @Test
    fun `right password starts a session with a hardened cookie`() =
        hub {
            val response = client.login("right")
            assertEquals(HttpStatusCode.NoContent, response.status)
            val cookie = response.headers[HttpHeaders.SetCookie]!!
            assertEquals(true, cookie.startsWith("__Host-session="))
            assertEquals(listOf("Path=/", "Secure", "HttpOnly", "SameSite=Strict"), cookie.split("; ").subList(1, 5))
            val session = "username = 'thomas' AND password_at = '2026-11-11T02:00:00Z' AND expires_at = '2026-11-11T10:00:00Z'"
            assertEquals("1", count("SELECT COUNT(*) FROM sessions WHERE $session AND length(id_hash) = 64"))
            assertEquals("1", count("SELECT COUNT(*) FROM activity WHERE source = 'hub' AND action = 'sign_in' AND actor = 'thomas'"))
        }

    @Test
    fun `wrong password answers 401 and starts nothing`() =
        hub {
            val response = client.login("wrong")
            assertEquals(HttpStatusCode.Unauthorized, response.status)
            assertEquals("""{"code":"wrong_credentials","message":"Wrong username or password"}""", response.bodyAsText())
            assertEquals(null, response.headers[HttpHeaders.SetCookie])
            assertEquals("0", count("SELECT COUNT(*) FROM sessions"))
        }

    @Test
    fun `sixth try in a minute is rate limited, right password or wrong`() =
        hub {
            val passwords = listOf("wrong", "right", "wrong", "right", "right")
            val tries = passwords.mapIndexed { i, password -> client.login(password, "198.51.100.$i").status.value }
            assertEquals(listOf(401, 204, 401, 204, 204), tries)
            val sixth = client.login("right", "198.51.100.99")
            assertEquals(HttpStatusCode.TooManyRequests, sixth.status)
            assertEquals("""{"code":"rate_limited","message":"Too many requests"}""", sixth.bodyAsText())
        }

    @Test
    fun `me answers for a session and 401 without one`() =
        hub {
            val cookie = client.login("right").cookie()
            val me = client.get("/api/auth/me") { header(HttpHeaders.Cookie, cookie) }.bodyAsText()
            contract("me", me)
            assertEquals(ME, me)
            val anonymous = client.get("/api/auth/me")
            assertEquals(HttpStatusCode.Unauthorized, anonymous.status)
            assertEquals("""{"code":"not_signed_in","message":"Sign in first"}""", anonymous.bodyAsText())
        }

    @Test
    fun `session ends at logout`() =
        hub {
            val cookie = client.login("right").cookie()
            val logout =
                client.post("/api/auth/logout") {
                    header(HttpHeaders.Origin, HUB_ORIGIN)
                    header(HttpHeaders.XForwardedProto, "https")
                    header(HttpHeaders.Cookie, cookie)
                }
            assertEquals(HttpStatusCode.NoContent, logout.status)
            assertEquals("0", count("SELECT COUNT(*) FROM sessions"))
            assertEquals(HttpStatusCode.Unauthorized, client.get("/api/auth/me") { header(HttpHeaders.Cookie, cookie) }.status)
        }

    @Test
    fun `session ends after eight hours`() =
        hub {
            val cookie = client.login("right").cookie()
            clock.now = START + Duration.ofHours(8) - Duration.ofSeconds(1)
            assertEquals(HttpStatusCode.OK, client.get("/api/auth/me") { header(HttpHeaders.Cookie, cookie) }.status)
            clock.now = START + Duration.ofHours(8)
            assertEquals(HttpStatusCode.Unauthorized, client.get("/api/auth/me") { header(HttpHeaders.Cookie, cookie) }.status)
        }

    @Test
    fun `malformed sign-in body answers bad_request`() =
        hub {
            val response =
                client.post("/api/auth/login") {
                    header(HttpHeaders.Origin, HUB_ORIGIN)
                    contentType(ContentType.Application.Json)
                    setBody("{not json")
                }
            assertEquals(HttpStatusCode.BadRequest, response.status)
            assertEquals("""{"code":"bad_request","message":"Bad request"}""", response.bodyAsText())
        }

    @Test
    fun `prune deletes only the sessions that have ended`() =
        hub {
            client.login("right")
            clock.now = START + Duration.ofHours(1)
            client.login("right")
            clock.now = START + Duration.ofHours(8)
            service.prune()
            assertEquals("1", count("SELECT COUNT(*) FROM sessions"))
            assertEquals("1", count("SELECT COUNT(*) FROM sessions WHERE created_at = '2026-11-11T03:00:00Z'"))
        }

    @Test
    fun `a system account is refused before the registry is asked, right password or wrong`() =
        hub {
            for (password in listOf("right", "wrong")) {
                val response = client.login(password, username = "hub-bot")
                assertEquals(HttpStatusCode.Forbidden, response.status)
                assertEquals(SYSTEM_ACCOUNT, response.bodyAsText())
            }
            assertEquals(0, asked)
            val passkey = assertFailsWith<ApiException> { service.startSession("hub-bot", passwordEntered = false) }
            assertEquals("system_account", passkey.code)
            assertEquals("0", count("SELECT COUNT(*) FROM sessions"))
        }

    @Test
    fun `a session a system account already holds counts as none`() =
        hub {
            write(
                "INSERT INTO sessions (id_hash, username, created_at, expires_at) " +
                    "VALUES ('${sessionHash("old")}', 'hub-bot', '2026-11-11T01:00:00Z', '2026-11-11T09:00:00Z')",
            )
            assertEquals(null, service.user("old"))
        }
}
