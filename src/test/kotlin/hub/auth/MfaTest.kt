package hub.auth

import hub.TestClock
import hub.contract
import hub.db.Db
import hub.db.Migrations
import hub.db.connect
import hub.db.scalar
import hub.db.update
import hub.htpasswdOf
import hub.http.plugins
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
import java.math.BigInteger
import java.nio.file.Path
import java.sql.Connection
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

private const val HUB_ORIGIN = "https://hub.example.com"
private const val SIGN_KEY = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
private const val ENCRYPT_KEY = "000102030405060708090a0b0c0d0e0f"
private const val MFA = "/api/auth/mfa"
private const val OFF =
    """{"enabled":false,"required":false,"totpSince":null,"passkeyCount":0,"recoveryCodesLeft":0,"defaultMethod":null}"""
private const val MFA_REQUIRED = """{"code":"mfa_required","message":"Admins need multi-factor authentication"}"""
private const val PASSWORD_REQUIRED = """{"code":"password_required","message":"Enter your password first"}"""
private val CODE = Regex("[0-9a-hjkmnp-tv-z]{5}-[0-9a-hjkmnp-tv-z]{5}")
private val START = Instant.parse("2026-12-24T02:00:00Z")

class MfaTest {
    @TempDir
    lateinit var dir: Path

    private val clock = TestClock(START)
    private lateinit var database: Database

    private fun hub(test: suspend ApplicationTestBuilder.() -> Unit) =
        testApplication {
            database = connect(dir.resolve("hub.db").toString())
            Migrations.apply(database)
            val db = Db(database)
            val htpasswd = htpasswdOf(dir, "thomas", "minh")
            val auth = AuthService(db, htpasswd, setOf("thomas"), setOf("hub-bot"), "registry.example.com", clock)
            val passkeys = PasskeyService(db, relyingParty(HUB_ORIGIN, PasskeyCredentials(db)), htpasswd, auth, clock)
            application {
                plugins(HUB_ORIGIN)
                authPlugins(SIGN_KEY, ENCRYPT_KEY, auth)
                routing {
                    authRoutes(auth)
                    passkeyRoutes(passkeys)
                    mfaRoutes(MfaService(db, Sealer(ByteArray(32)), clock))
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

    private suspend fun HttpClient.status(cookie: String) = send(HttpMethod.Get, MFA, cookie).bodyAsText()

    private suspend fun HttpClient.enable(
        cookie: String,
        code: String,
    ) = send(HttpMethod.Post, "$MFA/totp/enable", cookie, """{"code":"$code"}""")

    private suspend fun HttpClient.setUpApp(cookie: String): List<String>? {
        val setup = Json.decodeFromString<TotpSetup>(send(HttpMethod.Post, "$MFA/totp/setup", cookie).bodyAsText())
        val code = totpCode(secret(setup.secret), clock.now.epochSecond / 30)
        return Json.decodeFromString<NewCodes>(enable(cookie, code).bodyAsText()).recoveryCodes
    }

    private fun secret(text: String): ByteArray {
        val digits = text.map { "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(it).toString(32) }.joinToString("")
        val bytes = BigInteger(digits, 32).toByteArray().takeLast(20).toByteArray()
        return ByteArray(20 - bytes.size) + bytes
    }

    private fun addPasskey(
        @Suppress("SameParameterValue") id: String,
        username: String,
    ) = transaction(database) {
        (connection.connection as Connection).update(
            "INSERT INTO passkeys (credential_id, username, public_key, sign_count, nickname, created_at) " +
                "VALUES ('$id', '$username', x'00', 0, 'Pixel', '2026-12-01T00:00:00Z')",
        )
    }

    private fun sql(query: String) = transaction(database) { (connection.connection as Connection).scalar(query) }

    @Test
    fun `the first right code turns multi-factor authentication on and shows ten recovery codes once`() =
        hub {
            val minh = client.signIn("minh")
            assertEquals(OFF, client.status(minh))
            val early = client.enable(minh, "000000")
            assertEquals(400, early.status.value)
            assertEquals("""{"code":"mfa_failed","message":"That code didn't work"}""", early.bodyAsText())

            val codes = client.setUpApp(minh)!!
            assertEquals(10, codes.distinct().count(CODE::matches))
            val on = client.status(minh)
            contract("mfa", on)
            assertEquals(
                """{"enabled":true,"required":false,"totpSince":"2026-12-24T02:00:00Z","passkeyCount":0,"recoveryCodesLeft":10,"defaultMethod":"totp"}""",
                on,
            )
            assertEquals("48", sql("SELECT length(secret_enc) FROM mfa_totp"))
            assertEquals("1", sql("SELECT COUNT(*) FROM mfa_recovery_codes WHERE code_hash = '${sessionHash(codes[0])}'"))

            assertEquals(null, client.setUpApp(minh))
            assertEquals("1", sql("SELECT COUNT(*) FROM mfa_recovery_codes WHERE code_hash = '${sessionHash(codes[0])}'"))
        }

    @Test
    fun `every change needs a password from the last five minutes`() =
        hub {
            val minh = client.signIn("minh")
            clock.now = START + Duration.ofMinutes(5).plusSeconds(1)
            val changes =
                listOf(
                    client.send(HttpMethod.Post, "$MFA/totp/setup", minh),
                    client.enable(minh, "000000"),
                    client.send(HttpMethod.Delete, "$MFA/totp", minh),
                    client.send(HttpMethod.Post, "$MFA/recovery-codes", minh),
                    client.send(HttpMethod.Delete, MFA, minh),
                )
            assertEquals(List(5) { PASSWORD_REQUIRED }, changes.map { it.bodyAsText() })
            assertEquals(OFF, client.status(minh))
        }

    @Test
    fun `a passkey and recovery codes turn it on, and new codes replace the old ones`() =
        hub {
            addPasskey("key-1", "minh")
            val minh = client.signIn("minh")
            assertEquals(false, client.status(minh).contains("\"enabled\":true"))
            val old = Json.decodeFromString<NewCodes>(client.send(HttpMethod.Post, "$MFA/recovery-codes", minh).bodyAsText())
            assertEquals(true, client.status(minh).contains("\"enabled\":true"))
            client.send(HttpMethod.Post, "$MFA/recovery-codes", minh)
            assertEquals("10", sql("SELECT COUNT(*) FROM mfa_recovery_codes"))
            assertEquals("0", sql("SELECT COUNT(*) FROM mfa_recovery_codes WHERE code_hash = '${sessionHash(old.recoveryCodes!![0])}'"))
        }

    @Test
    fun `a member turns it off and keeps their passkeys, and the last factor takes the codes with it`() =
        hub {
            addPasskey("key-1", "minh")
            val minh = client.signIn("minh")
            client.setUpApp(minh)
            assertEquals(204, client.send(HttpMethod.Delete, MFA, minh).status.value)
            assertEquals(OFF.replace("\"passkeyCount\":0", "\"passkeyCount\":1"), client.status(minh))

            client.setUpApp(minh)
            assertEquals(204, client.send(HttpMethod.Delete, "$MFA/totp", minh).status.value)
            assertEquals("10", sql("SELECT COUNT(*) FROM mfa_recovery_codes"))
            assertEquals(204, client.send(HttpMethod.Delete, "/api/auth/passkeys/key-1", minh).status.value)
            assertEquals(OFF, client.status(minh))
        }

    @Test
    fun `an admin swaps factors but never drops the last one`() =
        hub {
            val thomas = client.signIn("thomas")
            client.setUpApp(thomas)
            val refused = listOf(client.send(HttpMethod.Delete, MFA, thomas), client.send(HttpMethod.Delete, "$MFA/totp", thomas))
            assertEquals(List(2) { MFA_REQUIRED }, refused.map { it.bodyAsText() })
            assertEquals("1", sql("SELECT COUNT(*) FROM mfa_totp"))

            addPasskey("key-1", "thomas")
            assertEquals(204, client.send(HttpMethod.Delete, "$MFA/totp", thomas).status.value)
            assertEquals(MFA_REQUIRED, client.send(HttpMethod.Delete, "/api/auth/passkeys/key-1", thomas).bodyAsText())
            assertEquals("1", sql("SELECT COUNT(*) FROM passkeys"))
        }

    @Test
    fun `the default method comes first at sign-in, needs no password, and goes with the app`() =
        hub {
            val minh = client.signIn("minh")
            client.setUpApp(minh)
            val passkey = """{"method":"passkey"}"""
            assertEquals(400, client.send(HttpMethod.Put, "$MFA/default", minh, passkey).status.value)

            addPasskey("key-1", "minh")
            clock.now = START + Duration.ofMinutes(5).plusSeconds(1)
            assertEquals(204, client.send(HttpMethod.Put, "$MFA/default", minh, passkey).status.value)
            assertEquals(true, client.status(minh).contains("\"defaultMethod\":\"passkey\""))
            val login = client.send(HttpMethod.Post, "/api/auth/login", body = """{"username":"minh","password":"right"}""")
            assertEquals("""{"next":"mfa","methods":["passkey","totp","recovery"]}""", login.bodyAsText())

            clock.now = START
            client.send(HttpMethod.Delete, "$MFA/totp", minh)
            client.setUpApp(minh)
            assertEquals(true, client.status(minh).contains("\"defaultMethod\":\"totp\""))
        }
}
