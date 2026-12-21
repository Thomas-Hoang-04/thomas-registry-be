package hub.accounts

import hub.TestClock
import hub.auth.AuthService
import hub.auth.authPlugins
import hub.auth.authRoutes
import hub.auth.sessionHash
import hub.db.Db
import hub.db.Migrations
import hub.db.connect
import hub.db.scalar
import hub.htpasswdOf
import hub.http.plugins
import hub.skipTwoStepSetup
import hub.testSigner
import hub.tokens.Access
import hub.tokens.TokenService
import hub.tokens.tokenRoutes
import io.ktor.client.HttpClient
import io.ktor.client.request.basicAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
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
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.Connection
import java.time.Instant
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals

private const val HUB_ORIGIN = "https://hub.example.com"
private const val SIGN_KEY = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
private const val ENCRYPT_KEY = "000102030405060708090a0b0c0d0e0f"
private const val SYSTEM = "/api/system-accounts"
private const val CI = """{"username":"ci-test","description":"Builds aibox","scopes":[{"pattern":"aibox/*","access":"push"}]}"""
private const val PUSH = """{"pattern":"aibox/*","access":"push"}"""
private const val BASE_PULL = """{"description":null,"scopes":[{"pattern":"base/*","access":"pull"}]}"""
private const val INVALID = """{"code":"invalid_username","message":"Use 3–32 lowercase letters, digits, - or _"}"""
private const val TAKEN = """{"code":"username_taken","message":"That username is taken"}"""
private const val SCOPE_INVALID = """{"code":"scope_invalid","message":"Add at least one repository pattern"}"""
private const val BAD_REQUEST = """{"code":"bad_request","message":"Bad request"}"""
private const val PROTECTED = """{"code":"protected_account","message":"This account can't be changed here"}"""
private const val NOT_FOUND = """{"code":"not_found","message":"No such account"}"""
private const val NOT_ADMIN = """{"code":"not_admin","message":"Admins only"}"""
private const val SYSTEM_ACCOUNT = """{"code":"system_account","message":"System accounts can't sign in to the hub"}"""
private const val ACTIONS = "SELECT group_concat(action, ' ') FROM (SELECT action FROM activity WHERE target = 'ci-test' ORDER BY id)"
private val SECRET = Regex("thub_sys_[0-9A-Za-z]{40}")
private val START = Instant.parse("2026-12-28T02:00:00Z")

private fun named(username: String) = """{"username":"$username","scopes":[{"pattern":"aibox/*","access":"push"}]}"""

class SystemAccountsTest {
    @TempDir
    lateinit var dir: Path

    private val clock = TestClock(START)
    private lateinit var database: Database

    private fun hub(test: suspend ApplicationTestBuilder.() -> Unit) =
        testApplication {
            database = connect(dir.resolve("hub.db").toString())
            Migrations.apply(database)
            skipTwoStepSetup(database)
            val db = Db(database)
            val htpasswd = htpasswdOf(dir, "thomas", "minh")
            val auth = AuthService(db, htpasswd, setOf("thomas"), setOf("hub-bot"), "registry.example.com", clock)
            val tokens = TokenService(db, htpasswd, testSigner, setOf("hub-bot"), "hub.example.com", clock)
            application {
                plugins(HUB_ORIGIN)
                authPlugins(SIGN_KEY, ENCRYPT_KEY, auth)
                routing {
                    authRoutes(auth)
                    accountRoutes(AccountsService(db, htpasswd, setOf("thomas"), "hub-bot", clock))
                    systemAccountRoutes(SystemAccountsService(db, htpasswd, "hub-bot", clock))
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

    private suspend fun HttpClient.added(cookie: String): String =
        Json.decodeFromString<SystemSecret>(send(HttpMethod.Post, SYSTEM, cookie, CI).bodyAsText()).secret

    private suspend fun HttpClient.registryToken(
        username: String,
        secret: String,
        vararg scopes: String,
    ): HttpResponse =
        get("/api/registry/token") {
            scopes.forEach { parameter("scope", it) }
            basicAuth(username, secret)
            header("X-Real-IP", "203.0.113.7")
        }

    private suspend fun HttpResponse.access(): List<String> {
        val token =
            Json
                .parseToJsonElement(bodyAsText())
                .jsonObject
                .getValue("token")
                .jsonPrimitive.content
        val claims = Json.parseToJsonElement(String(Base64.getUrlDecoder().decode(token.split(".")[1]))).jsonObject
        return Json
            .decodeFromString<List<Access>>(
                claims.getValue("access").toString(),
            ).map { "${it.name}:${it.actions.joinToString(",")}" }
    }

    private fun sql(query: String) = transaction(database) { (connection.connection as Connection).scalar(query) }

    @Test
    fun `an admin adds a System account whose secret is shown once, kept as its hash, and opens only what its scopes match`() =
        hub {
            val thomas = client.signIn("thomas")
            val added = client.send(HttpMethod.Post, SYSTEM, thomas, CI)
            assertEquals(201, added.status.value)
            val secret = Json.decodeFromString<SystemSecret>(added.bodyAsText())
            assertEquals("ci-test", secret.username)
            assertEquals(true, SECRET.matches(secret.secret))
            assertEquals("1", sql("SELECT COUNT(*) FROM system_accounts WHERE secret_hash = '${sessionHash(secret.secret)}'"))
            assertEquals("thomas ci-test", sql("SELECT actor || ' ' || target FROM activity WHERE action = 'add_system_account'"))
            val answer = client.registryToken("ci-test", secret.secret, "repository:aibox/app:pull,push", "repository:base/alpine:pull")
            assertEquals(listOf("aibox/app:pull,push"), answer.access())
        }

    @Test
    fun `a name follows the username rules and is free among people, System accounts and hub-bot, both ways`() =
        hub {
            val thomas = client.signIn("thomas")
            client.added(thomas)
            val invalid = listOf("Ci", "c", "c.i").map { client.send(HttpMethod.Post, SYSTEM, thomas, named(it)) }
            assertEquals(List(3) { INVALID }, invalid.map { it.bodyAsText() })
            val taken = listOf("minh", "hub-bot", "ci-test").map { client.send(HttpMethod.Post, SYSTEM, thomas, named(it)) }
            assertEquals(List(3) { TAKEN }, taken.map { it.bodyAsText() })
            assertEquals(List(3) { 409 }, taken.map { it.status.value })

            val people =
                listOf(
                    "ci-test",
                    "hub-bot",
                ).map { client.send(HttpMethod.Post, "/api/accounts", thomas, """{"username":"$it"}""") }
            assertEquals(List(2) { TAKEN }, people.map { it.bodyAsText() })
        }

    @Test
    fun `scopes need at least one pattern of repository characters, access is pull or push, and a scope given twice is kept once`() =
        hub {
            val thomas = client.signIn("thomas")
            val malformed =
                listOf(
                    "[]",
                    """[{"pattern":"","access":"pull"}]""",
                    """[{"pattern":"Aibox/*","access":"pull"}]""",
                    """[{"pattern":"aibox app","access":"pull"}]""",
                ).map { client.send(HttpMethod.Post, SYSTEM, thomas, """{"username":"ci-test","scopes":$it}""") }
            assertEquals(List(4) { SCOPE_INVALID }, malformed.map { it.bodyAsText() })
            val delete = """{"username":"ci-test","scopes":[{"pattern":"aibox/*","access":"delete"}]}"""
            assertEquals(BAD_REQUEST, client.send(HttpMethod.Post, SYSTEM, thomas, delete).bodyAsText())
            assertEquals("0", sql("SELECT COUNT(*) FROM system_accounts"))

            val twice = """{"username":"ci-test","scopes":[$PUSH,$PUSH]}"""
            assertEquals(201, client.send(HttpMethod.Post, SYSTEM, thomas, twice).status.value)
            assertEquals("[$PUSH]", sql("SELECT scopes FROM system_accounts"))
            client.send(HttpMethod.Put, "$SYSTEM/ci-test", thomas, """{"description":null,"scopes":[$PUSH,$PUSH]}""")
            assertEquals("[$PUSH]", sql("SELECT scopes FROM system_accounts"))
        }

    @Test
    fun `edit and rotate change what opens and which secret works, and remove stops it at once`() =
        hub {
            val thomas = client.signIn("thomas")
            val first = client.added(thomas)
            assertEquals(204, client.send(HttpMethod.Put, "$SYSTEM/ci-test", thomas, BASE_PULL).status.value)
            val answer = client.registryToken("ci-test", first, "repository:aibox/app:pull,push", "repository:base/alpine:pull,push")
            assertEquals(listOf("base/alpine:pull"), answer.access())

            val rotated = client.send(HttpMethod.Post, "$SYSTEM/ci-test/secret", thomas)
            assertEquals(200, rotated.status.value)
            val second = Json.decodeFromString<SystemSecret>(rotated.bodyAsText()).secret
            assertEquals(401, client.registryToken("ci-test", first).status.value)
            assertEquals(200, client.registryToken("ci-test", second).status.value)

            assertEquals(204, client.send(HttpMethod.Delete, "$SYSTEM/ci-test", thomas).status.value)
            assertEquals(401, client.registryToken("ci-test", second).status.value)
            assertEquals("add_system_account edit_system_account rotate_system_secret remove_system_account", sql(ACTIONS))
        }

    @Test
    fun `hub-bot is protected, an unknown name is not_found, and a member gets not_admin`() =
        hub {
            val thomas = client.signIn("thomas")
            val minh = client.signIn("minh")
            val bot =
                listOf(
                    client.send(HttpMethod.Put, "$SYSTEM/hub-bot", thomas, BASE_PULL),
                    client.send(HttpMethod.Post, "$SYSTEM/hub-bot/secret", thomas),
                    client.send(HttpMethod.Delete, "$SYSTEM/hub-bot", thomas),
                )
            assertEquals(List(3) { PROTECTED }, bot.map { it.bodyAsText() })
            val unknown =
                listOf(
                    client.send(HttpMethod.Put, "$SYSTEM/nobody", thomas, BASE_PULL),
                    client.send(HttpMethod.Post, "$SYSTEM/nobody/secret", thomas),
                    client.send(HttpMethod.Delete, "$SYSTEM/nobody", thomas),
                )
            assertEquals(List(3) { NOT_FOUND }, unknown.map { it.bodyAsText() })
            val member =
                listOf(
                    client.send(HttpMethod.Post, SYSTEM, minh, CI),
                    client.send(HttpMethod.Put, "$SYSTEM/ci-test", minh, BASE_PULL),
                    client.send(HttpMethod.Post, "$SYSTEM/ci-test/secret", minh),
                    client.send(HttpMethod.Delete, "$SYSTEM/ci-test", minh),
                )
            assertEquals(List(4) { NOT_ADMIN }, member.map { it.bodyAsText() })
        }

    @Test
    fun `a System account can't sign in to the hub`() =
        hub {
            client.added(client.signIn("thomas"))
            val refused = client.send(HttpMethod.Post, "/api/auth/login", body = """{"username":"ci-test","password":"right"}""")
            assertEquals(403, refused.status.value)
            assertEquals(SYSTEM_ACCOUNT, refused.bodyAsText())
        }
}
