package hub.scanning

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import java.io.IOException
import java.nio.channels.UnresolvedAddressException

private const val ANSWER_MS = 3_000L

class TrivyServer(
    engine: HttpClientEngine,
    private val base: String,
) {
    private val http = HttpClient(engine) { install(HttpTimeout) { requestTimeoutMillis = ANSWER_MS } }

    suspend fun up(): Boolean =
        try {
            http.get("$base/version").status == HttpStatusCode.OK
        } catch (_: IOException) {
            false
        } catch (_: UnresolvedAddressException) {
            false
        }
}
