package hub.scanning

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException
import java.nio.channels.UnresolvedAddressException
import java.time.Instant
import java.time.temporal.ChronoUnit

private const val ANSWER_MS = 3_000L
private val DOWN = ServerStatus(false, null)
private val json = Json { ignoreUnknownKeys = true }

@Serializable
private data class Version(
    @SerialName("VulnerabilityDB") val database: Database? = null,
)

@Serializable
private data class Database(
    @SerialName("UpdatedAt") val updatedAt: String,
)

data class ServerStatus(
    val up: Boolean,
    val dbUpdatedAt: String?,
)

class TrivyServer(
    engine: HttpClientEngine,
    private val base: String,
) {
    private val http = HttpClient(engine) { install(HttpTimeout) { requestTimeoutMillis = ANSWER_MS } }

    suspend fun up(): Boolean = status().up

    suspend fun status(): ServerStatus =
        try {
            val response = http.get("$base/version")
            if (response.status == HttpStatusCode.OK) ServerStatus(true, updatedAt(response.bodyAsText())) else DOWN
        } catch (_: IOException) {
            DOWN
        } catch (_: UnresolvedAddressException) {
            DOWN
        }
}

private fun updatedAt(version: String): String? =
    json
        .decodeFromString<Version>(version)
        .database
        ?.let { Instant.parse(it.updatedAt).truncatedTo(ChronoUnit.SECONDS).toString() }
