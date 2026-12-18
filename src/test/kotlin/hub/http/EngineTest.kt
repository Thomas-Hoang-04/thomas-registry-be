package hub.http

import hub.registry.RegistryClient
import hub.registry.registryHttp
import hub.system.SystemService
import hub.system.systemRoutes
import hub.testSigner
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondOk
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.get
import io.ktor.http.HttpProtocolVersion
import io.ktor.http.HttpStatusCode
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import okhttp3.Protocol
import kotlin.test.Test
import kotlin.test.assertEquals

private const val HUB_ORIGIN = "https://hub.example.com"

class EngineTest {
    private fun health(
        engine: HttpClientEngine,
        version: HttpProtocolVersion,
    ) = runBlocking {
        val registry =
            RegistryClient(
                registryHttp(MockEngine { respondOk("{}") }, "0.7.2"),
                "http://registry:5000",
                "hub-bot",
                testSigner,
            )
        val server =
            embeddedServer(Netty, configure = { h2cConnector(0) }) {
                plugins(HUB_ORIGIN)
                routing { systemRoutes(SystemService(registry) { null }) }
            }.start()
        val port =
            server.engine
                .resolvedConnectors()
                .first()
                .port
        val response = HttpClient(engine).use { it.get("http://localhost:$port/api/system/health") }
        server.stop()
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(version, response.version)
    }

    @Test
    fun `answers HTTP2 with prior knowledge`() =
        health(OkHttp.create { config { protocols(listOf(Protocol.H2_PRIOR_KNOWLEDGE)) } }, HttpProtocolVersion.HTTP_2_0)

    @Test
    fun `still answers HTTP1`() = health(CIO.create(), HttpProtocolVersion.HTTP_1_1)
}
