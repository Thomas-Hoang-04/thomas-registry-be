package hub.registry

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.UserAgent

private const val REQUEST_TIMEOUT_MS = 10_000L

fun hubAgent(version: String) = "thomas-hub/$version"

fun registryHttp(
    engine: HttpClientEngine,
    version: String,
) = HttpClient(engine) {
    install(HttpTimeout) { requestTimeoutMillis = REQUEST_TIMEOUT_MS }
    install(UserAgent) { agent = hubAgent(version) }
}
