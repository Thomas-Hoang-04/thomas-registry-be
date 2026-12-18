package hub.system

import hub.TestClock
import hub.auth.AuthService
import hub.auth.authPlugins
import hub.auth.authRoutes
import hub.db.Db
import hub.db.Migrations
import hub.db.connect
import hub.db.scalar
import hub.http.plugins
import hub.registry.RegistryClient
import hub.registry.registryHttp
import hub.skipTwoStepSetup
import hub.sync.FakeRegistry
import io.ktor.client.HttpClient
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
import io.ktor.server.testing.testApplication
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
private const val SYNC_ROW = "SELECT at || ' ' || actor FROM activity WHERE action = 'sync'"

class ManualSyncTest {
    @TempDir
    lateinit var dir: Path

    private suspend fun HttpClient.signIn(username: String): String =
        post("/api/auth/login") {
            header(HttpHeaders.Origin, HUB_ORIGIN)
            contentType(ContentType.Application.Json)
            setBody("""{"username":"$username","password":"right"}""")
        }.headers[HttpHeaders.SetCookie]!!.substringBefore(";")

    private suspend fun HttpClient.sync(cookie: String): HttpResponse =
        post("/api/system/sync") {
            header(HttpHeaders.Cookie, cookie)
            header(HttpHeaders.Origin, HUB_ORIGIN)
        }

    @Test
    fun `an admin starts a full sync and leaves a row, and a member can't`() =
        testApplication {
            val database = connect(dir.resolve("hub.db").toString())
            Migrations.apply(database)
            skipTwoStepSetup(database)
            val db = Db(database)
            val registry = RegistryClient(registryHttp(FakeRegistry().engine, "0.6.0"), "http://registry:5000", "hub-bot", "bot-password")
            val clock = TestClock(Instant.parse("2026-11-12T07:00:00Z"))
            val auth = AuthService(db, registry, setOf("thomas"), setOf("hub-bot"), "registry.example.com", clock)
            var started = 0
            application {
                plugins(HUB_ORIGIN)
                authPlugins(SIGN_KEY, ENCRYPT_KEY, auth)
                routing {
                    authRoutes(auth)
                    syncRoutes(ManualSync(db, clock) { started++ })
                }
            }
            assertEquals(HttpStatusCode.Accepted, client.sync(client.signIn("thomas")).status)
            val member = client.sync(client.signIn("minh"))
            assertEquals("""{"code":"not_admin","message":"Admins only"}""", member.bodyAsText())
            assertEquals(1, started)
            val row = transaction(database) { (connection.connection as Connection).scalar(SYNC_ROW) }
            assertEquals("2026-11-12T07:00:00Z thomas", row)
        }
}
