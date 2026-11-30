package hub.events

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.temporal.ChronoUnit

@Serializable
data class Envelope(
    val events: List<Event>,
)

@Serializable
data class Event(
    val timestamp: String,
    val action: String,
    val target: Target,
    val request: Request,
    val actor: Actor = Actor(),
) {
    val at: Instant get() = Instant.parse(timestamp).truncatedTo(ChronoUnit.SECONDS)
    val addr get() = if (request.addr.count { it == ':' } == 1) request.addr.substringBefore(':') else request.addr
}

@Serializable
data class Target(
    val repository: String,
    val digest: String = "",
    val tag: String? = null,
)

@Serializable
data class Request(
    val addr: String = "",
    val method: String = "",
    @SerialName("useragent") val userAgent: String = "",
)

@Serializable
data class Actor(
    val name: String = "",
)
