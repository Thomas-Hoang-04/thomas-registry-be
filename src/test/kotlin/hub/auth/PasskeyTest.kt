package hub.auth

import hub.RIGHT_HASH
import hub.TestClock
import hub.accounts.Htpasswd
import hub.contract
import hub.db.Db
import hub.db.Migrations
import hub.db.connect
import hub.db.scalar
import hub.http.plugins
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.Connection
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals

private const val HUB_ORIGIN = "https://hub.example.com"
private const val SIGN_KEY = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
private const val ENCRYPT_KEY = "000102030405060708090a0b0c0d0e0f"
private const val HTPASSWD = $$"thomas:$$RIGHT_HASH\nminh:$$RIGHT_HASH\nhub-bot:$2y$10$c\n"
private const val CHROME_ON_WINDOWS =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
private const val REGISTER_OPTIONS = "/api/auth/passkey/register/options"
private const val LOGIN_OPTIONS = "/api/auth/passkey/login/options"
private const val PASSWORD_REQUIRED = """{"code":"password_required","message":"Enter your password first"}"""
private const val PASSKEY_FAILED = """{"code":"passkey_failed","message":"Couldn't sign in with this passkey"}"""
private const val CONFIRM = "/api/auth/confirm/passkey"
private const val CONFIRM_OPTIONS = "$CONFIRM/options"
private val SAMSUNG_PASS = UUID.fromString("53414d53-554e-4700-0000-000000000000")
private val NO_PROVIDER = UUID(0, 0)
private val START = Instant.parse("2026-11-11T02:00:00Z")

class PasskeyTest {
    @TempDir
    lateinit var dir: Path

    private val clock = TestClock(START)
    private lateinit var database: Database

    private fun hub(test: suspend ApplicationTestBuilder.() -> Unit) =
        testApplication {
            database = connect(dir.resolve("hub.db").toString())
            Migrations.apply(database)
            val htpasswd = Htpasswd(dir.resolve("htpasswd").also { it.writeText(HTPASSWD) })
            val db = Db(database)
            val auth = AuthService(db, htpasswd, setOf("thomas"), setOf("hub-bot"), "registry.example.com", clock)
            val passkeys = PasskeyService(db, relyingParty(HUB_ORIGIN, PasskeyCredentials(db)), htpasswd, auth, clock)
            application {
                plugins(HUB_ORIGIN)
                authPlugins(SIGN_KEY, ENCRYPT_KEY, auth)
                routing {
                    authRoutes(auth)
                    passkeyRoutes(passkeys)
                }
            }
            test()
        }

    private suspend fun HttpClient.signIn(username: String): String =
        post("/api/auth/login") {
            header(HttpHeaders.Origin, HUB_ORIGIN)
            header("X-Real-IP", "203.0.113.7")
            contentType(ContentType.Application.Json)
            setBody("""{"username":"$username","password":"right"}""")
        }.headers[HttpHeaders.SetCookie]!!.substringBefore(";")

    private suspend fun HttpClient.send(
        method: HttpMethod,
        path: String,
        cookie: String? = null,
        body: String = "{}",
    ): HttpResponse =
        request(path) {
            this.method = method
            header(HttpHeaders.Origin, HUB_ORIGIN)
            header(HttpHeaders.UserAgent, CHROME_ON_WINDOWS)
            if (cookie != null) header(HttpHeaders.Cookie, cookie)
            contentType(ContentType.Application.Json)
            setBody(body)
        }

    private suspend fun HttpClient.read(
        path: String,
        cookie: String,
    ) = get(path) { header(HttpHeaders.Cookie, cookie) }

    private suspend fun HttpClient.options(
        path: String,
        cookie: String? = null,
    ): JsonObject = Json.parseToJsonElement(send(HttpMethod.Post, path, cookie).bodyAsText()).jsonObject

    private suspend fun HttpClient.enroll(
        cookie: String,
        key: SoftAuthenticator,
        @Suppress("SameParameterValue") aaguid: UUID,
    ): HttpResponse = send(HttpMethod.Post, "/api/auth/passkey/register", cookie, key.register(options(REGISTER_OPTIONS, cookie), aaguid))

    private suspend fun HttpClient.passkeySignIn(
        key: SoftAuthenticator,
        username: String,
    ): HttpResponse = send(HttpMethod.Post, "/api/auth/passkey/login", body = key.signIn(options(LOGIN_OPTIONS), username))

    private fun sql(query: String) = transaction(database) { (connection.connection as Connection).scalar(query) }

    @Test
    fun `a passkey added after a recent password signs in, with no password time`() =
        hub {
            val password = client.signIn("thomas")
            val key = SoftAuthenticator(HUB_ORIGIN, "passkey-1")
            val options = client.options(REGISTER_OPTIONS, password)
            assertEquals(
                "hub.example.com",
                options
                    .getValue("rp")
                    .jsonObject
                    .getValue("id")
                    .jsonPrimitive.content,
            )
            assertEquals(
                "required",
                options
                    .getValue("authenticatorSelection")
                    .jsonObject
                    .getValue("residentKey")
                    .jsonPrimitive.content,
            )
            val added = client.send(HttpMethod.Post, "/api/auth/passkey/register", password, key.register(options, SAMSUNG_PASS))
            assertEquals(HttpStatusCode.Created, added.status)
            assertEquals("""{"id":"${key.id}","nickname":"Samsung Pass"}""", added.bodyAsText())
            assertEquals(true, client.read("/api/auth/me", password).bodyAsText().contains("\"passkeyCount\":1"))

            clock.now = START + Duration.ofMinutes(1)
            val signedIn = client.passkeySignIn(key, "thomas")
            assertEquals(HttpStatusCode.NoContent, signedIn.status)
            val passkey = signedIn.headers[HttpHeaders.SetCookie]!!.substringBefore(";")
            assertEquals(HttpStatusCode.OK, client.read("/api/auth/me", passkey).status)
            assertEquals("1", sql("SELECT COUNT(*) FROM sessions WHERE password_at IS NULL"))
            assertEquals("2", sql("SELECT COUNT(*) FROM activity WHERE action = 'sign_in' AND actor = 'thomas'"))

            val list = client.read("/api/auth/passkeys", password).bodyAsText()
            contract("passkeys", list)
            assertEquals(
                """[{"id":"${key.id}","nickname":"Samsung Pass","createdAt":"2026-11-11T02:00:00Z",""" +
                    """"lastUsedAt":"2026-11-11T02:01:00Z","backedUp":true,"provider":"Samsung Pass"}]""",
                list,
            )
            assertEquals(PASSWORD_REQUIRED, client.send(HttpMethod.Post, REGISTER_OPTIONS, passkey).bodyAsText())
        }

    @Test
    fun `adding a passkey needs a password from the last five minutes, and an old challenge fails`() =
        hub {
            val cookie = client.signIn("thomas")
            val key = SoftAuthenticator(HUB_ORIGIN, "passkey-2")
            val early = client.options(REGISTER_OPTIONS, cookie)
            clock.now = START + Duration.ofMinutes(5)
            assertEquals(HttpStatusCode.OK, client.send(HttpMethod.Post, REGISTER_OPTIONS, cookie).status)
            clock.now = START + Duration.ofMinutes(5).plusSeconds(1)
            val late = client.send(HttpMethod.Post, REGISTER_OPTIONS, cookie)
            assertEquals(HttpStatusCode.Forbidden, late.status)
            assertEquals(PASSWORD_REQUIRED, late.bodyAsText())

            val stale = client.send(HttpMethod.Post, "/api/auth/passkey/register", cookie, key.register(early, NO_PROVIDER))
            assertEquals(HttpStatusCode.BadRequest, stale.status)
            assertEquals("""{"code":"passkey_failed","message":"This passkey couldn't be added"}""", stale.bodyAsText())
            assertEquals("0", sql("SELECT COUNT(*) FROM passkeys"))
        }

    @Test
    fun `a used challenge fails, and so does a passkey whose account left htpasswd`() =
        hub {
            val key = SoftAuthenticator(HUB_ORIGIN, "passkey-3")
            client.enroll(client.signIn("minh"), key, NO_PROVIDER)
            val response = key.signIn(client.options(LOGIN_OPTIONS), "minh")
            assertEquals(HttpStatusCode.NoContent, client.send(HttpMethod.Post, "/api/auth/passkey/login", body = response).status)
            val replay = client.send(HttpMethod.Post, "/api/auth/passkey/login", body = response)
            assertEquals(HttpStatusCode.Unauthorized, replay.status)
            assertEquals(PASSKEY_FAILED, replay.bodyAsText())

            dir.resolve("htpasswd").writeText($$"thomas:$2y$10$a\nhub-bot:$2y$10$c\n")
            val removed = client.passkeySignIn(key, "minh")
            assertEquals(HttpStatusCode.Unauthorized, removed.status)
            assertEquals(PASSKEY_FAILED, removed.bodyAsText())
            assertEquals("1", sql("SELECT sign_count FROM passkeys"))
        }

    @Test
    fun `you rename and remove only your own passkeys`() =
        hub {
            val thomas = client.signIn("thomas")
            val minh = client.signIn("minh")
            val key = SoftAuthenticator(HUB_ORIGIN, "passkey-4")
            assertEquals("""{"id":"${key.id}","nickname":"Chrome on Windows"}""", client.enroll(thomas, key, NO_PROVIDER).bodyAsText())
            val path = "/api/auth/passkeys/${key.id}"

            val others =
                listOf(client.send(HttpMethod.Patch, path, minh, """{"nickname":"Mine"}"""), client.send(HttpMethod.Delete, path, minh))
            assertEquals(listOf(404, 404), others.map { it.status.value })
            val invalid = listOf("", "a".repeat(65)).map { client.send(HttpMethod.Patch, path, thomas, """{"nickname":"$it"}""") }
            assertEquals(listOf(400, 400), invalid.map { it.status.value })
            assertEquals(true, invalid.all { it.bodyAsText().contains("\"nickname_invalid\"") })

            assertEquals(HttpStatusCode.NoContent, client.send(HttpMethod.Patch, path, thomas, """{"nickname":"Work laptop"}""").status)
            assertEquals("Work laptop", sql("SELECT nickname FROM passkeys"))
            assertEquals(HttpStatusCode.NoContent, client.send(HttpMethod.Delete, path, thomas).status)
            assertEquals("0", sql("SELECT COUNT(*) FROM passkeys"))
        }

    @Test
    fun `your own passkey confirms it's you for five minutes, and someone else's doesn't`() =
        hub {
            val thomas = client.signIn("thomas")
            val key = SoftAuthenticator(HUB_ORIGIN, "passkey-5")
            client.enroll(thomas, key, NO_PROVIDER)
            val other = SoftAuthenticator(HUB_ORIGIN, "passkey-6")
            client.enroll(client.signIn("minh"), other, NO_PROVIDER)
            clock.now = START + Duration.ofMinutes(10)
            assertEquals(PASSWORD_REQUIRED, client.send(HttpMethod.Post, REGISTER_OPTIONS, thomas).bodyAsText())

            val wrong = client.send(HttpMethod.Post, CONFIRM, thomas, other.signIn(client.options(CONFIRM_OPTIONS, thomas), "minh"))
            assertEquals(HttpStatusCode.Forbidden, wrong.status)
            assertEquals("""{"code":"passkey_failed","message":"Couldn't confirm with this passkey"}""", wrong.bodyAsText())
            assertEquals(PASSWORD_REQUIRED, client.send(HttpMethod.Post, REGISTER_OPTIONS, thomas).bodyAsText())

            val right = client.send(HttpMethod.Post, CONFIRM, thomas, key.signIn(client.options(CONFIRM_OPTIONS, thomas), "thomas"))
            assertEquals(HttpStatusCode.NoContent, right.status)
            assertEquals(HttpStatusCode.OK, client.send(HttpMethod.Post, REGISTER_OPTIONS, thomas).status)
            assertEquals("0", sql("SELECT MAX(wrong_passwords) FROM sessions"))
        }
}
