package hub.auth

import hub.TestClock
import hub.accounts.Htpasswd
import hub.db.Db
import hub.db.Migrations
import hub.db.connect
import hub.db.scalar
import hub.http.plugins
import hub.registry.RegistryClient
import hub.registry.registryHttp
import hub.skipTwoStepSetup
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
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import java.nio.file.Path
import java.sql.Connection
import java.time.Duration
import java.time.Instant
import kotlin.io.path.readLines
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals

private const val HUB_ORIGIN = "https://hub.tom-box.stream"
private const val SIGN_KEY = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
private const val ENCRYPT_KEY = "000102030405060708090a0b0c0d0e0f"
private const val RIGHT = "Basic dGhvbWFzOnJpZ2h0"
private const val HTPASSWD = $$"thomas:$2y$10$old\nhub-bot:$2y$10$bot\n"
private const val NEW_PASSWORD = "correct-horse-battery"
private const val HOME = "203.0.113.7"
private const val ELSEWHERE = "198.51.100.9"
private const val CONFIRM_RIGHT = """{"password":"right"}"""
private const val CONFIRM_WRONG = """{"password":"wrong"}"""
private val START = Instant.parse("2026-11-11T02:00:00Z")

class PasswordTest {
    @TempDir
    lateinit var dir: Path

    private val clock = TestClock(START)
    private lateinit var database: Database

    private fun hub(test: suspend ApplicationTestBuilder.() -> Unit) =
        testApplication {
            database = connect(dir.resolve("hub.db").toString())
            Migrations.apply(database)
            skipTwoStepSetup(database)
            val htpasswd = dir.resolve("htpasswd").also { it.writeText(HTPASSWD) }
            val engine =
                MockEngine { request ->
                    val right = request.headers.getAll(HttpHeaders.Authorization) == listOf(RIGHT)
                    respond("{}", if (right) HttpStatusCode.OK else HttpStatusCode.Unauthorized)
                }
            val db = Db(database)
            val registry = RegistryClient(registryHttp(engine, "0.5.0"), "http://registry:5000", "hub-bot", "bot-password")
            val auth = AuthService(db, registry, setOf("thomas"), setOf("hub-bot"), "registry.tom-box.stream", clock)
            val passwords = PasswordService(db, registry, Htpasswd(htpasswd), clock)
            application {
                plugins(HUB_ORIGIN)
                authPlugins(SIGN_KEY, ENCRYPT_KEY, auth)
                routing {
                    authRoutes(auth)
                    passwordRoutes(passwords)
                }
            }
            test()
        }

    private suspend fun HttpClient.signIn(): String =
        post("/api/auth/login") {
            header(HttpHeaders.Origin, HUB_ORIGIN)
            header("X-Real-IP", HOME)
            contentType(ContentType.Application.Json)
            setBody("""{"username":"thomas","password":"right"}""")
        }.headers[HttpHeaders.SetCookie]!!.substringBefore(";")

    private suspend fun HttpClient.send(
        path: String,
        cookie: String,
        body: String,
        address: String = HOME,
    ): HttpResponse =
        post(path) {
            header(HttpHeaders.Origin, HUB_ORIGIN)
            header(HttpHeaders.Cookie, cookie)
            header("X-Real-IP", address)
            contentType(ContentType.Application.Json)
            setBody(body)
        }

    private suspend fun HttpClient.me(cookie: String) = get("/api/auth/me") { header(HttpHeaders.Cookie, cookie) }.status

    private fun sql(query: String) = transaction(database) { (connection.connection as Connection).scalar(query) }

    private fun change(
        current: String,
        next: String,
    ) = """{"currentPassword":"$current","newPassword":"$next"}"""

    @Test
    fun `confirm records when the password was entered, and counts a wrong one`() =
        hub {
            val cookie = client.signIn()
            clock.now = START + Duration.ofMinutes(10)
            assertEquals(HttpStatusCode.NoContent, client.send("/api/auth/confirm", cookie, CONFIRM_RIGHT).status)
            assertEquals("2026-11-11T02:10:00Z", sql("SELECT password_at FROM sessions"))

            val wrong = client.send("/api/auth/confirm", cookie, CONFIRM_WRONG)
            assertEquals(HttpStatusCode.Forbidden, wrong.status)
            assertEquals("""{"code":"wrong_password","message":"Current password is wrong"}""", wrong.bodyAsText())
            assertEquals("1", sql("SELECT wrong_passwords FROM sessions"))
            assertEquals("2026-11-11T02:10:00Z", sql("SELECT password_at FROM sessions"))
        }

    @Test
    fun `a change writes the new hash, keeps this session, ends the others, and is recorded`() =
        hub {
            val here = client.signIn()
            val there = client.signIn()
            assertEquals(HttpStatusCode.NoContent, client.send("/api/auth/password", here, change("right", NEW_PASSWORD)).status)
            val lines = dir.resolve("htpasswd").readLines()
            assertEquals(true, BCryptPasswordEncoder().matches(NEW_PASSWORD, lines[0].substringAfter("thomas:")))
            assertEquals($$"hub-bot:$2y$10$bot", lines[1])
            assertEquals(HttpStatusCode.OK, client.me(here))
            assertEquals(HttpStatusCode.Unauthorized, client.me(there))
            assertEquals("thomas thomas", sql("SELECT actor || ' ' || target FROM activity WHERE action = 'change_password'"))
        }

    @Test
    fun `a new password must be 12 to 72 printable ASCII characters, and a bad one costs no wrong password`() =
        hub {
            val cookie = client.signIn()
            val invalid = """{"code":"password_invalid","message":"Use 12–72 printable ASCII characters"}"""
            val answers =
                listOf("eleven-char", "a".repeat(73), "mật-khẩu-dài-quá")
                    .map { client.send("/api/auth/password", cookie, change("wrong", it)) }
            assertEquals(List(3) { HttpStatusCode.BadRequest }, answers.map { it.status })
            assertEquals(List(3) { invalid }, answers.map { it.bodyAsText() })
            assertEquals("0", sql("SELECT wrong_passwords FROM sessions"))
            assertEquals(HTPASSWD, dir.resolve("htpasswd").readText())
        }

    @Test
    fun `the fifth wrong password across both endpoints ends the session`() =
        hub {
            val cookie = client.signIn()
            val tries =
                listOf(
                    client.send("/api/auth/confirm", cookie, CONFIRM_WRONG, ELSEWHERE),
                    client.send("/api/auth/password", cookie, change("wrong", NEW_PASSWORD), ELSEWHERE),
                    client.send("/api/auth/confirm", cookie, CONFIRM_WRONG, ELSEWHERE),
                    client.send("/api/auth/password", cookie, change("wrong", NEW_PASSWORD), ELSEWHERE),
                    client.send("/api/auth/confirm", cookie, CONFIRM_WRONG, ELSEWHERE),
                )
            assertEquals(listOf(403, 403, 403, 403, 401), tries.map { it.status.value })
            assertEquals("""{"code":"not_signed_in","message":"Signed out after five wrong passwords"}""", tries[4].bodyAsText())
            assertEquals("0", sql("SELECT COUNT(*) FROM sessions"))
            assertEquals(HttpStatusCode.Unauthorized, client.me(cookie))
            assertEquals(HTPASSWD, dir.resolve("htpasswd").readText())
        }

    @Test
    fun `sign-in, confirm and password share one limit of five tries a minute`() =
        hub {
            val cookie = client.signIn()
            val confirms = List(4) { client.send("/api/auth/confirm", cookie, CONFIRM_RIGHT).status.value }
            assertEquals(List(4) { 204 }, confirms)
            val sixth = client.send("/api/auth/password", cookie, change("right", NEW_PASSWORD))
            assertEquals(HttpStatusCode.TooManyRequests, sixth.status)
            assertEquals("""{"code":"rate_limited","message":"Too many requests"}""", sixth.bodyAsText())
            assertEquals(HTPASSWD, dir.resolve("htpasswd").readText())
        }
}
