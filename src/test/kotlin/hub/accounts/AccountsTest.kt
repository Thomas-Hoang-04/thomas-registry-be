package hub.accounts

import hub.RIGHT_HASH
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
import hub.http.plugins
import hub.skipTwoStepSetup
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.delete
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
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.io.TempDir
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import java.nio.file.Path
import java.sql.Connection
import java.time.Instant
import kotlin.io.path.readLines
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals

private const val HUB_ORIGIN = "https://hub.tom-box.stream"
private const val SIGN_KEY = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
private const val ENCRYPT_KEY = "000102030405060708090a0b0c0d0e0f"
private const val HTPASSWD = $$"thomas:$$RIGHT_HASH\nminh:$$RIGHT_HASH\nhub-bot:$2y$10$bot\n"
private const val SEED =
    """
    INSERT INTO passkeys (credential_id, username, public_key, sign_count, nickname, created_at)
      VALUES ('key-1', 'thomas', x'00', 0, 'Windows Hello', '2026-11-01T00:00:00Z'),
             ('key-2', 'minh', x'00', 0, 'Pixel', '2026-11-01T00:00:00Z');
    INSERT INTO repo_images (repo, digest, pushed_by) VALUES ('team/app', 'sha256:1111', 'minh'), ('team/tool', 'sha256:2222', 'minh');
    INSERT INTO activity (at, source, action, actor) VALUES ('2026-11-01T00:00:00Z', 'hub', 'sign_in', 'dan');
    INSERT INTO system_accounts (username, description, scopes, secret_hash, created_by, created_at)
      VALUES ('ci', 'Builds aibox', '[{"pattern":"aibox/*","access":"push"}]', 'a', 'thomas', '2026-11-10T00:00:00Z');
    """
private const val NOT_SYSTEM = """"description":null,"scopes":null,"lastUsedAt":null,"createdBy":null"""
private const val TWO_STEP =
    """
    INSERT INTO mfa_totp (username, secret_enc, last_step, created_at) VALUES ('minh', x'00', 1, '2026-11-10T00:00:00Z');
    INSERT INTO mfa_recovery_codes (username, code_hash) VALUES ('minh', 'a');
    """
private const val MINH_FACTORS =
    """
    SELECT (SELECT COUNT(*) FROM mfa_totp WHERE username = 'minh') || ' ' ||
      (SELECT COUNT(*) FROM mfa_recovery_codes WHERE username = 'minh') || ' ' ||
      (SELECT COUNT(*) FROM passkeys WHERE username = 'minh')
    """
private const val MINH_TOKEN =
    """
    INSERT INTO access_tokens (id, username, name, token_hash, scope, created_at)
      VALUES ('t1', 'minh', 'Jetson', 'a', 'read', '2026-11-10T00:00:00Z');
    """
private const val MINH_TOKENS = "SELECT COUNT(*) FROM access_tokens WHERE username = 'minh'"
private val START = Instant.parse("2026-11-11T02:00:00Z")

class AccountsTest {
    @TempDir
    lateinit var dir: Path

    private lateinit var database: Database

    private fun sql(query: String) = transaction(database) { (connection.connection as Connection).scalar(query) }

    private fun hub(test: suspend ApplicationTestBuilder.() -> Unit) =
        testApplication {
            database = connect(dir.resolve("hub.db").toString())
            Migrations.apply(database)
            skipTwoStepSetup(database)
            transaction(database) { (connection.connection as Connection).update(SEED) }
            val htpasswd = Htpasswd(dir.resolve("htpasswd").also { it.writeText(HTPASSWD) })
            val db = Db(database)
            val clock = TestClock(START)
            val auth = AuthService(db, htpasswd, setOf("thomas"), setOf("hub-bot"), "registry.tom-box.stream", clock)
            val accounts = AccountsService(db, htpasswd, setOf("thomas"), "hub-bot", clock)
            application {
                plugins(HUB_ORIGIN)
                authPlugins(SIGN_KEY, ENCRYPT_KEY, auth)
                routing {
                    authRoutes(auth)
                    accountRoutes(accounts)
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
        method: String,
        path: String,
        cookie: String,
        body: String? = null,
    ): HttpResponse {
        val request: HttpRequestBuilder.() -> Unit = {
            header(HttpHeaders.Origin, HUB_ORIGIN)
            header(HttpHeaders.Cookie, cookie)
            if (body != null) {
                contentType(ContentType.Application.Json)
                setBody(body)
            }
        }
        return when (method) {
            "GET" -> get(path, request)
            "POST" -> post(path, request)
            else -> delete(path, request)
        }
    }

    private fun line(username: String) =
        dir
            .resolve("htpasswd")
            .readLines()
            .firstOrNull { it.startsWith("$username:") }
            ?.substringAfter(":")

    private fun password(body: String) =
        Json
            .parseToJsonElement(body)
            .jsonObject["password"]!!
            .jsonPrimitive.content

    @Test
    fun `an admin sees people, then hub-bot and the System accounts, with multi-factor authentication and what each may do`() =
        hub {
            val thomas = client.signIn("thomas")
            client.signIn("minh")
            val body = client.send("GET", "/api/accounts", thomas).bodyAsText()
            contract("accounts", body)
            assertEquals(
                """[{"username":"thomas","role":"admin","twoStep":"required",$NOT_SYSTEM,"passkeyCount":1,"imageCount":0,""" +
                    """"lastSignInAt":"2026-11-11T02:00:00Z","canReset":false,"canRemove":false},""" +
                    """{"username":"minh","role":"member","twoStep":"off",$NOT_SYSTEM,"passkeyCount":1,"imageCount":2,""" +
                    """"lastSignInAt":"2026-11-11T02:00:00Z","canReset":true,"canRemove":true},""" +
                    """{"username":"hub-bot","role":"system","twoStep":null,$NOT_SYSTEM,"passkeyCount":0,"imageCount":0,""" +
                    """"lastSignInAt":null,"canReset":false,"canRemove":false},""" +
                    """{"username":"ci","role":"system","twoStep":null,"description":"Builds aibox",""" +
                    """"scopes":[{"pattern":"aibox/*","access":"push"}],"lastUsedAt":null,"createdBy":"thomas",""" +
                    """"passkeyCount":0,"imageCount":0,"lastSignInAt":null,"canReset":true,"canRemove":true}]""",
                body,
            )
        }

    @Test
    fun `a member gets not_admin on every account endpoint`() =
        hub {
            val minh = client.signIn("minh")
            val answers =
                listOf(
                    client.send("GET", "/api/accounts", minh),
                    client.send("POST", "/api/accounts", minh, """{"username":"dan"}"""),
                    client.send("POST", "/api/accounts/thomas/password", minh, "{}"),
                    client.send("DELETE", "/api/accounts/thomas", minh),
                )
            assertEquals(List(4) { """{"code":"not_admin","message":"Admins only"}""" }, answers.map { it.bodyAsText() })
            assertEquals(List(4) { HttpStatusCode.Forbidden }, answers.map { it.status })
        }

    @Test
    fun `add writes a bcrypt line, answers the password once, and starts the name's sign-ins afresh`() =
        hub {
            val thomas = client.signIn("thomas")
            val added = client.send("POST", "/api/accounts", thomas, """{"username":"dan"}""")
            assertEquals(HttpStatusCode.Created, added.status)
            val password = password(added.bodyAsText())
            assertEquals(true, BCryptPasswordEncoder().matches(password, line("dan")!!))
            assertEquals("thomas dan", sql("SELECT actor || ' ' || target FROM activity WHERE action = 'add_account'"))
            val dan =
                """{"username":"dan","role":"member","twoStep":"off",$NOT_SYSTEM,"passkeyCount":0,"imageCount":0,"lastSignInAt":null"""
            assertEquals(true, client.send("GET", "/api/accounts", thomas).bodyAsText().contains(dan))

            val taken = client.send("POST", "/api/accounts", thomas, """{"username":"hub-bot"}""")
            assertEquals(HttpStatusCode.Conflict, taken.status)
            assertEquals("""{"code":"username_taken","message":"That username is taken"}""", taken.bodyAsText())
            val invalid =
                listOf(
                    "Dan",
                    "da",
                    "d".repeat(33),
                    "dan.k",
                ).map { client.send("POST", "/api/accounts", thomas, """{"username":"$it"}""") }
            assertEquals(List(4) { HttpStatusCode.BadRequest }, invalid.map { it.status })
            assertEquals(true, invalid.all { it.bodyAsText().contains("\"invalid_username\"") })
        }

    @Test
    fun `reset rewrites the line, ends the user's sessions, and removes passkeys unless told not to`() =
        hub {
            val thomas = client.signIn("thomas")
            val minh = client.signIn("minh")
            val reset = client.send("POST", "/api/accounts/minh/password", thomas, "{}")
            assertEquals(HttpStatusCode.OK, reset.status)
            assertEquals(true, BCryptPasswordEncoder().matches(password(reset.bodyAsText()), line("minh")!!))
            assertEquals(HttpStatusCode.Unauthorized, client.send("GET", "/api/auth/me", minh).status)
            assertEquals("0", sql("SELECT COUNT(*) FROM passkeys WHERE username = 'minh'"))

            transaction(database) {
                (connection.connection as Connection).update(
                    "INSERT INTO passkeys (credential_id, username, public_key, sign_count, nickname, created_at) " +
                        "VALUES ('key-3', 'minh', x'00', 0, 'Pixel', '2026-11-11T02:00:00Z')",
                )
            }
            client.send("POST", "/api/accounts/minh/password", thomas, """{"removePasskeys":false}""")
            assertEquals("1", sql("SELECT COUNT(*) FROM passkeys WHERE username = 'minh'"))
            assertEquals("2", sql("SELECT COUNT(*) FROM activity WHERE action = 'reset_password' AND target = 'minh'"))

            val refused = listOf("thomas", "hub-bot", "nobody").map { client.send("POST", "/api/accounts/$it/password", thomas, "{}") }
            assertEquals(listOf(403, 403, 404), refused.map { it.status.value })
            assertEquals(true, refused[0].bodyAsText().contains("\"protected_account\""))
            assertEquals(true, refused[2].bodyAsText().contains("\"not_found\""))
        }

    @Test
    fun `reset removes access tokens unless told not to, and remove always does`() =
        hub {
            val thomas = client.signIn("thomas")
            transaction(database) { (connection.connection as Connection).update(MINH_TOKEN) }
            client.send("POST", "/api/accounts/minh/password", thomas, """{"removeTokens":false}""")
            assertEquals("1", sql(MINH_TOKENS))
            client.send("POST", "/api/accounts/minh/password", thomas, "{}")
            assertEquals("0", sql(MINH_TOKENS))

            transaction(database) { (connection.connection as Connection).update(MINH_TOKEN) }
            client.send("DELETE", "/api/accounts/minh", thomas)
            assertEquals("0", sql(MINH_TOKENS))
        }

    @Test
    fun `an admin resets someone's multi-factor authentication, and removing an account takes its codes too`() =
        hub {
            val thomas = client.signIn("thomas")
            val minh = client.signIn("minh")
            transaction(database) { (connection.connection as Connection).update(TWO_STEP) }
            assertEquals(HttpStatusCode.Forbidden, client.send("POST", "/api/accounts/thomas/mfa-reset", minh, "{}").status)

            val kept = client.send("POST", "/api/accounts/minh/mfa-reset", thomas, """{"removePasskeys":false}""")
            assertEquals(HttpStatusCode.NoContent, kept.status)
            assertEquals("0 0 1", sql(MINH_FACTORS))
            assertEquals(HttpStatusCode.Unauthorized, client.send("GET", "/api/auth/me", minh).status)
            assertEquals("thomas minh", sql("SELECT actor || ' ' || target FROM activity WHERE action = 'reset_mfa'"))
            client.send("POST", "/api/accounts/minh/mfa-reset", thomas, "{}")
            assertEquals("0 0 0", sql(MINH_FACTORS))

            val refused = listOf("thomas", "hub-bot", "nobody").map { client.send("POST", "/api/accounts/$it/mfa-reset", thomas, "{}") }
            assertEquals(listOf(403, 403, 404), refused.map { it.status.value })

            transaction(database) { (connection.connection as Connection).update(TWO_STEP) }
            client.send("DELETE", "/api/accounts/minh", thomas)
            assertEquals("0 0 0", sql(MINH_FACTORS))
        }

    @Test
    fun `remove deletes the line, sessions and passkeys, and protects admins and hub-bot`() =
        hub {
            val thomas = client.signIn("thomas")
            val minh = client.signIn("minh")
            assertEquals(HttpStatusCode.NoContent, client.send("DELETE", "/api/accounts/minh", thomas).status)
            assertEquals(null, line("minh"))
            assertEquals(HttpStatusCode.Unauthorized, client.send("GET", "/api/auth/me", minh).status)
            assertEquals("0", sql("SELECT COUNT(*) FROM passkeys WHERE username = 'minh'"))
            assertEquals("2", sql("SELECT COUNT(*) FROM repo_images WHERE pushed_by = 'minh'"))
            assertEquals("thomas minh", sql("SELECT actor || ' ' || target FROM activity WHERE action = 'remove_account'"))

            val refused = listOf("thomas", "hub-bot", "minh").map { client.send("DELETE", "/api/accounts/$it", thomas) }
            assertEquals(listOf(403, 403, 404), refused.map { it.status.value })
        }
}
