package hub.system

import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

fun Route.systemRoutes(service: SystemService) {
    get("/api/system/health") { call.respond(service.health()) }
}
