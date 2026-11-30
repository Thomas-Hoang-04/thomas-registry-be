package hub.events

import hub.sync.IndexQueue
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import kotlinx.serialization.json.Json

private val json = Json { ignoreUnknownKeys = true }

fun Route.eventRoutes(
    queue: IndexQueue,
    service: EventService,
) {
    authenticate(EVENTS) {
        post("/events") {
            val envelope = json.decodeFromString<Envelope>(call.receiveText())
            envelope.events.forEach { event -> queue.add { service.apply(event) } }
            call.respond(HttpStatusCode.OK)
        }
    }
}
