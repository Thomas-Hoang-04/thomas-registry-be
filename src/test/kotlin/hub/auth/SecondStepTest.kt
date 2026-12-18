package hub.auth

import hub.TestClock
import hub.accounts.Htpasswd
import hub.contract
import hub.db.Db
import hub.db.MfaTotp
import hub.db.Migrations
import hub.db.connect
import hub.db.scalar
import hub.db.update
import hub.http.plugins
import hub.registry.RegistryClient
import hub.registry.registryHttp
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondOk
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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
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
private const val MFA = "/api/auth/mfa"
private const val MFA_FAILED = """{"code":"mfa_failed","message":"That code didn't work"}"""
private const val NOT_SIGNED_IN = """{"code":"not_signed_in","message":"Sign in first"}"""
private const val SETUP_REQUIRED = """{"code":"mfa_setup_required","message":"Set up two-step sign-in first"}"""
private val MFA_COOKIE = Regex("__Host-mfa=[^;]+; Max-Age=300; .*Path=/; Secure; HttpOnly; SameSite=Strict.*")
private val SECRET = ByteArray(20) { it.toByte() }
private val START = Instant.parse("2026-12-25T02:00:00Z")

class SecondStepTest {
    @TempDir
    lateinit var dir: Path

    private val clock = TestClock(START)
    private val sealer = Sealer(ByteArray(32))
    private lateinit var database: Database
    private var visitors = 0

    private fun hub(test: suspend ApplicationTestBuilder.() -> Unit) =
        testApplication {
            database = connect(dir.resolve("hub.db").toString())
            Migrations.apply(database)
            val db = Db(database)
            val engine = MockEngine { respondOk("{}") }
            val registry = RegistryClient(registryHttp(engine, "0.8.0"), "http://registry:5000", "hub-bot", "bot-password")
            val auth = AuthService(db, registry, setOf("thomas"), setOf("hub-bot"), "registry.example.com", clock)
            val htpasswd = Htpasswd(dir.resolve("htpasswd").also { it.writeText("thomas:x\nminh:x\nlan:x\n") })
            val passkeys = PasskeyService(db, relyingParty(HUB_ORIGIN, PasskeyCredentials(db)), htpasswd, auth, clock)
            application {
                plugins(HUB_ORIGIN)
                authPlugins(SIGN_KEY, ENCRYPT_KEY, auth)
                routing {
                    authRoutes(auth)
                    passwordRoutes(PasswordService(db, registry, htpasswd, clock))
                    passkeyRoutes(passkeys)
                    mfaRoutes(MfaService(db, sealer, clock))
                    secondStepRoutes(SecondStep(db, sealer, auth, passkeys, clock))
                }
            }
            test()
        }

    private suspend fun HttpClient.send(
        method: HttpMethod,
        path: String,
        cookie: String = "",
        body: String = "{}",
        visitor: String = "visitor-${visitors++}",
    ): HttpResponse =
        request(path) {
            this.method = method
            header(HttpHeaders.Origin, HUB_ORIGIN)
            header(HttpHeaders.Cookie, cookie)
            header("X-Real-IP", visitor)
            contentType(ContentType.Application.Json)
            setBody(body)
        }

    private suspend fun HttpClient.login(
        username: String,
        visitor: String = "visitor-${visitors++}",
    ) = send(HttpMethod.Post, "/api/auth/login", body = """{"username":"$username","password":"right"}""", visitor = visitor)

    private suspend fun HttpClient.code(
        factor: String,
        cookie: String,
        code: String,
        visitor: String = "visitor-${visitors++}",
    ) = send(HttpMethod.Post, "$MFA/$factor", cookie, """{"code":"$code"}""", visitor)

    private suspend fun HttpClient.me(cookie: String) = send(HttpMethod.Get, "/api/auth/me", cookie).bodyAsText()

    private suspend fun HttpClient.addPasskey(
        cookie: String,
        key: SoftAuthenticator,
    ) {
        val options = send(HttpMethod.Post, "/api/auth/passkey/register/options", cookie).json()
        send(HttpMethod.Post, "/api/auth/passkey/register", cookie, key.register(options, UUID(0, 0)))
    }

    private suspend fun HttpResponse.json() = Json.parseToJsonElement(bodyAsText()).jsonObject

    private fun HttpResponse.cookie(name: String) =
        headers
            .getAll(HttpHeaders.SetCookie)!!
            .single { it.startsWith("$name=") }
            .substringBefore(";")

    private fun codeNow() = totpCode(SECRET, clock.now.epochSecond / 30)

    private fun turnOn(
        @Suppress("SameParameterValue") username: String,
    ): List<String> =
        transaction(database) {
            MfaTotp.insert {
                it[MfaTotp.username] = username
                it[secretEnc] = sealer.seal(SECRET)
                it[lastStep] = 0
                it[createdAt] = START.toString()
            }
            replaceCodes(username)
        }

    private fun sql(query: String) = transaction(database) { (connection.connection as Connection).scalar(query) }

    private fun write(query: String) = transaction(database) { (connection.connection as Connection).update(query) }

    @Test
    fun `a right password opens a pending sign-in, and a right code starts the session, once`() =
        hub {
            turnOn("minh")
            val login = client.login("minh")
            contract("mfa-login", login.bodyAsText())
            assertEquals("""{"next":"mfa","methods":["totp","recovery"]}""", login.bodyAsText())
            assertEquals(true, MFA_COOKIE.matches(login.headers.getAll(HttpHeaders.SetCookie)!!.single()))
            assertEquals("0", sql("SELECT COUNT(*) FROM sessions"))

            val signedIn = client.code("totp", login.cookie("__Host-mfa"), codeNow())
            assertEquals(204, signedIn.status.value)
            assertEquals(
                """{"username":"minh","admin":false,"passkeyCount":0,"registryHost":"registry.example.com","mfaSetupRequired":false,"twoStep":true}""",
                client.me(signedIn.cookie("__Host-session")),
            )
            assertEquals("1", sql("SELECT COUNT(*) FROM sessions WHERE password_at = '$START'"))

            assertEquals(NOT_SIGNED_IN, client.code("totp", login.cookie("__Host-mfa"), codeNow()).bodyAsText())
            val replay = client.code("totp", client.login("minh").cookie("__Host-mfa"), codeNow())
            assertEquals(401, replay.status.value)
            assertEquals(MFA_FAILED, replay.bodyAsText())
        }

    @Test
    fun `the fifth wrong code ends a pending sign-in, and so do five minutes`() =
        hub {
            turnOn("minh")
            val pending = client.login("minh").cookie("__Host-mfa")
            val wrong = List(5) { client.code(if (it % 2 == 0) "totp" else "recovery", pending, "000000") }
            assertEquals(List(5) { MFA_FAILED }, wrong.map { it.bodyAsText() })
            assertEquals(NOT_SIGNED_IN, client.code("totp", pending, codeNow()).bodyAsText())

            val late = client.login("minh").cookie("__Host-mfa")
            clock.now = START + Duration.ofMinutes(5)
            assertEquals(NOT_SIGNED_IN, client.code("totp", late, codeNow()).bodyAsText())
        }

    @Test
    fun `codes share the sign-in limit`() =
        hub {
            turnOn("minh")
            val pending = client.login("minh", "one").cookie("__Host-mfa")
            val tries = List(5) { client.code("totp", pending, "000000", "one").status.value }
            assertEquals(listOf(401, 401, 401, 401, 429), tries)
        }

    @Test
    fun `a recovery code works once, however it is typed`() =
        hub {
            val codes = turnOn("minh")
            val typed = codes[0].replace("-", " ").uppercase()
            val signedIn = client.code("recovery", client.login("minh").cookie("__Host-mfa"), typed)
            assertEquals(204, signedIn.status.value)
            assertEquals("minh", sql("SELECT actor FROM activity WHERE action = 'mfa_recovery_used'"))
            assertEquals(MFA_FAILED, client.code("recovery", client.login("minh").cookie("__Host-mfa"), codes[0]).bodyAsText())

            write("UPDATE mfa_recovery_codes SET used_at = '$START'")
            assertEquals("""{"next":"mfa","methods":["totp"]}""", client.login("minh").bodyAsText())
        }

    @Test
    fun `a passkey is a second step for its own account, and enough on its own`() =
        hub {
            val mine = SoftAuthenticator(HUB_ORIGIN, "minh-key")
            val other = SoftAuthenticator(HUB_ORIGIN, "lan-key")
            client.addPasskey(client.login("minh").cookie("__Host-session"), mine)
            client.addPasskey(client.login("lan").cookie("__Host-session"), other)
            transaction(database) { replaceCodes("minh") }

            val login = client.login("minh")
            assertEquals("""{"next":"mfa","methods":["passkey","recovery"]}""", login.bodyAsText())
            val pending = login.cookie("__Host-mfa")
            val options = client.send(HttpMethod.Post, "$MFA/passkey/options", pending).json()
            val allowed = options.getValue("allowCredentials").jsonArray
            assertEquals(listOf("\"${mine.id}\""), allowed.map { it.jsonObject.getValue("id").toString() })
            assertEquals(MFA_FAILED, client.send(HttpMethod.Post, "$MFA/passkey", pending, other.signIn(options, "lan")).bodyAsText())
            val again = client.send(HttpMethod.Post, "$MFA/passkey/options", pending).json()
            assertEquals(204, client.send(HttpMethod.Post, "$MFA/passkey", pending, mine.signIn(again, "minh")).status.value)

            val start = client.send(HttpMethod.Post, "/api/auth/passkey/login/options").json()
            val alone = client.send(HttpMethod.Post, "/api/auth/passkey/login", body = mine.signIn(start, "minh"))
            assertEquals(204, alone.status.value)
            assertEquals(true, client.me(alone.cookie("__Host-session")).contains("\"twoStep\":true"))
        }

    @Test
    fun `an admin without two-step sign-in reaches only setup until it is done`() =
        hub {
            val thomas = client.login("thomas").cookie("__Host-session")
            assertEquals(true, client.me(thomas).contains("\"mfaSetupRequired\":true"))
            val change = """{"currentPassword":"right","newPassword":"short"}"""
            val refused = client.send(HttpMethod.Post, "/api/auth/password", thomas, change)
            assertEquals(403, refused.status.value)
            assertEquals(SETUP_REQUIRED, refused.bodyAsText())

            assertEquals(204, client.send(HttpMethod.Post, "/api/auth/confirm", thomas, """{"password":"right"}""").status.value)
            client.addPasskey(thomas, SoftAuthenticator(HUB_ORIGIN, "thomas-key"))
            assertEquals(200, client.send(HttpMethod.Get, "/api/auth/passkeys", thomas).status.value)
            assertEquals(SETUP_REQUIRED, client.send(HttpMethod.Post, "/api/auth/password", thomas, change).bodyAsText())
            assertEquals(200, client.send(HttpMethod.Post, "$MFA/recovery-codes", thomas).status.value)

            assertEquals(true, client.me(thomas).contains("\"mfaSetupRequired\":false,\"twoStep\":true"))
            assertEquals(400, client.send(HttpMethod.Post, "/api/auth/password", thomas, change).status.value)
            assertEquals(204, client.send(HttpMethod.Post, "/api/auth/logout", thomas).status.value)
        }
}
