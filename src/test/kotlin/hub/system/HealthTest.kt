package hub.system

import hub.http.plugins
import hub.registry.RegistryClient
import hub.registry.registryHttp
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
    private fun health(registryStatus: HttpStatusCode) =
        testApplication {
            val registry =
                RegistryClient(
                    registryHttp(MockEngine { respond("{}", registryStatus) }, "0.2.0"),
                    "http://registry:5000",
                    "hub-bot",
                    "bot-password",
                )
            application {
                plugins(HUB_ORIGIN)
                routing { systemRoutes(SystemService(registry)) }
            }
            val response = client.get("/api/system/health")
            assertEquals(HttpStatusCode.OK, response.status)
            val state = if (registryStatus == HttpStatusCode.OK) "up" else "down"
            assertEquals("""{"registry":"$state","lastSyncAt":null}""", response.bodyAsText())
        }

    @Test
    fun `registry answering 200 is up`() = health(HttpStatusCode.OK)

    @Test
    fun `registry answering 502 is down`() = health(HttpStatusCode.BadGateway)

    @Test
    fun `registry refusing hub-bot is down`() = health(HttpStatusCode.Unauthorized)
}
