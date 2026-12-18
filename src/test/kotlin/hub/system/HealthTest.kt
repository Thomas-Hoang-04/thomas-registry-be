package hub.system

import hub.contract
import hub.http.plugins
import hub.registry.RegistryClient
import hub.registry.registryHttp
import hub.testSigner
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals

private const val HUB_ORIGIN = "https://hub.example.com"

class HealthTest {
    private fun health(
        registryStatus: HttpStatusCode,
        lastSyncAt: String? = null,
    ) = testApplication {
        val registry =
            RegistryClient(
                registryHttp(MockEngine { respond("{}", registryStatus) }, "0.2.0"),
                "http://registry:5000",
                "hub-bot",
                testSigner,
            )
        application {
            plugins(HUB_ORIGIN)
            routing {
                systemRoutes(
                    SystemService(registry) { lastSyncAt },
                )
            }
        }
        val response = client.get("/api/system/health")
        assertEquals(HttpStatusCode.OK, response.status)
        val state = if (registryStatus == HttpStatusCode.OK) "up" else "down"
        val synced = lastSyncAt?.let { "\"$it\"" }
        val body = response.bodyAsText()
        lastSyncAt?.let { contract("health", body) }
        assertEquals("""{"registry":"$state","lastSyncAt":$synced}""", body)
    }

    @Test
    fun `registry answering 200 is up`() = health(HttpStatusCode.OK)

    @Test
    fun `registry answering 502 is down`() = health(HttpStatusCode.BadGateway)

    @Test
    fun `registry refusing hub-bot is down`() = health(HttpStatusCode.Unauthorized)

    @Test
    fun `carries the time of the last full sync`() = health(HttpStatusCode.OK, "2026-11-12T02:00:00Z")
}
