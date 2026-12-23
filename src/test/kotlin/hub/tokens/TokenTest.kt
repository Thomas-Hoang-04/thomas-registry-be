package hub.tokens

import hub.TestClock
import hub.auth.sessionHash
import hub.db.Db
import hub.db.Migrations
import hub.db.connect
import hub.db.scalar
import hub.db.update
import hub.htpasswdOf
import hub.http.plugins
import hub.testSigner
import io.ktor.client.HttpClient
import io.ktor.client.request.basicAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.Connection
import java.time.Duration
import java.time.Instant
import java.util.Base64
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals

private const val HUB_ORIGIN = "https://hub.example.com"
private const val APP = "repository:team/app:pull,push"
private const val WRITE = "thub_write"
private const val READ = "thub_read"
private const val OLD = "thub_old"
private const val SYSTEM = "thub_sys_ci"
private const val WRONG = """{"errors":[{"code":"UNAUTHORIZED","message":"Wrong username, password or token"}]}"""
private const val TWO_STEP =
    """{"errors":[{"code":"UNAUTHORIZED","message":"Multi-factor authentication is on. Use an access token from hub.example.com"}]}"""
private const val TOO_MANY = """{"errors":[{"code":"TOOMANYREQUESTS","message":"Too many failed sign-ins. Wait a minute."}]}"""
private const val LAST_USED = "SELECT last_used_at || ' ' || last_used_addr FROM access_tokens WHERE id = 't1'"
private val START = Instant.parse("2026-12-26T02:00:00Z")

private fun seed() =
    """
    INSERT INTO mfa_totp (username, secret_enc, last_step, created_at) VALUES ('minh', x'00', 1, '2026-12-01T00:00:00Z');
    INSERT INTO mfa_recovery_codes (username, code_hash) VALUES ('minh', 'a');
    INSERT INTO access_tokens (id, username, name, token_hash, scope, created_at, expires_at) VALUES
      ('t1', 'minh', 'Workstation', '${sessionHash(WRITE)}', 'write', '2026-12-01T00:00:00Z', NULL),
      ('t2', 'minh', 'Jetson', '${sessionHash(READ)}', 'read', '2026-12-01T00:00:00Z', '2027-01-01T00:00:00Z'),
      ('t3', 'minh', 'Old', '${sessionHash(OLD)}', 'write', '2026-11-01T00:00:00Z', '2026-12-01T00:00:00Z');
    INSERT INTO system_accounts (username, scopes, secret_hash, created_by, created_at)
      VALUES ('ci', '[{"pattern":"aibox/*","access":"push"},{"pattern":"base/*","access":"pull"}]',
        '${sessionHash(SYSTEM)}', 'thomas', '2026-12-01T00:00:00Z');
    """

class TokenTest {
    @TempDir
    lateinit var dir: Path

    private val clock = TestClock(START)
    private lateinit var database: Database

    private fun hub(test: suspend ApplicationTestBuilder.() -> Unit) =
        testApplication {
            database = connect(dir.resolve("hub.db").toString())
            Migrations.apply(database)
            write(seed())
            val htpasswd = htpasswdOf(dir, "thomas", "minh", "hub-bot")
            val service = TokenService(Db(database), htpasswd, testSigner, setOf("hub-bot"), "hub.example.com", clock)
            application {
                plugins(HUB_ORIGIN)
                routing { tokenRoutes(service) }
            }
            test()
        }

    private suspend fun HttpClient.token(
        username: String,
        secret: String,
        vararg scopes: String,
        addr: String = "203.0.113.7",
    ): HttpResponse =
        get("/api/registry/token") {
            parameter("service", "registry.example.com")
            scopes.forEach { parameter("scope", it) }
            basicAuth(username, secret)
            header("X-Real-IP", addr)
        }

    private suspend fun HttpResponse.access(): List<String> {
        val token =
            Json
                .parseToJsonElement(bodyAsText())
                .jsonObject
                .getValue("token")
                .jsonPrimitive.content
        val claims = Json.parseToJsonElement(String(Base64.getUrlDecoder().decode(token.split(".")[1]))).jsonObject
        val access = Json.decodeFromString<List<Access>>(claims.getValue("access").toString())
        return access.map { "${it.type}:${it.name}:${it.actions.joinToString(",")}" }
    }

    private fun sql(query: String) = transaction(database) { (connection.connection as Connection).scalar(query) }

    private fun write(query: String) = transaction(database) { (connection.connection as Connection).update(query) }

    @Test
    fun `a password without multi-factor authentication gets pull and push, never delete or the catalog`() =
        hub {
            val answer = client.token("thomas", "right", "repository:team/app:pull,push,delete", "registry:catalog:*")
            assertEquals(200, answer.status.value)
            assertEquals(listOf(APP), answer.access())
            val body = Json.parseToJsonElement(answer.bodyAsText()).jsonObject
            assertEquals(body.getValue("token"), body.getValue("access_token"))
            assertEquals("300 \"2026-12-26T02:00:00Z\"", "${body.getValue("expires_in")} ${body.getValue("issued_at")}")
        }

    @Test
    fun `a password is refused when multi-factor authentication is on, and for hub-bot`() =
        hub {
            val minh = client.token("minh", "right", APP)
            assertEquals(401, minh.status.value)
            assertEquals(TWO_STEP, minh.bodyAsText())
            assertEquals(WRONG, client.token("hub-bot", "right", APP).bodyAsText())
            assertEquals(WRONG, client.token("thomas", "wrong", APP).bodyAsText())
        }

    @Test
    fun `a post answers 405, so docker asks again with a get`() =
        hub {
            assertEquals(405, client.post("/api/registry/token").status.value)
        }

    @Test
    fun `an access token grants its own scope, for its own account, until it expires or goes`() =
        hub {
            assertEquals(listOf(APP), client.token("minh", WRITE, APP, addr = "198.51.100.1").access())
            assertEquals(listOf("repository:team/app:pull"), client.token("minh", READ, APP).access())
            assertEquals("2026-12-26T02:00:00Z 198.51.100.1", sql(LAST_USED))
            assertEquals(WRONG, client.token("thomas", WRITE, APP).bodyAsText())
            assertEquals(WRONG, client.token("minh", OLD, APP).bodyAsText())
            write("DELETE FROM access_tokens WHERE id = 't1'")
            assertEquals(WRONG, client.token("minh", WRITE, APP).bodyAsText())
        }

    @Test
    fun `a System account secret grants what its patterns match, under its own name only`() =
        hub {
            val answer =
                client.token(
                    "ci",
                    SYSTEM,
                    "repository:aibox/app:pull,push",
                    "repository:aiboxer/x:pull",
                    "repository:base/alpine:pull,push",
                )
            assertEquals(listOf("repository:aibox/app:pull,push", "repository:base/alpine:pull"), answer.access())
            assertEquals("2026-12-26T02:00:00Z", sql("SELECT last_used_at FROM system_accounts"))
            assertEquals(WRONG, client.token("thomas", SYSTEM, APP).bodyAsText())
        }

    @Test
    fun `a right password is checked once in five minutes`() =
        hub {
            client.token("thomas", "right", APP)
            dir.resolve("htpasswd").writeText("thomas:changed\n")
            assertEquals(200, client.token("thomas", "right", APP).status.value)
            clock.now = START + Duration.ofMinutes(5)
            assertEquals(WRONG, client.token("thomas", "right", APP).bodyAsText())
        }

    @Test
    fun `the thirty-first failure in a minute from one address is refused`() =
        hub {
            val tries = List(31) { client.token("thomas", "wrong", APP, addr = "198.51.100.9").status.value }
            assertEquals(List(30) { 401 } + 429, tries)
            assertEquals(TOO_MANY, client.token("thomas", "right", APP, addr = "198.51.100.9").bodyAsText())
            assertEquals(200, client.token("thomas", "right", APP).status.value)
            clock.now = START + Duration.ofMinutes(1)
            assertEquals(200, client.token("thomas", "right", APP, addr = "198.51.100.9").status.value)
        }
}
