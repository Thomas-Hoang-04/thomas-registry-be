package hub.system

import hub.auth.SESSION
import hub.auth.admin
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post

fun Route.systemRoutes(service: SystemService) {
    get("/api/system/health") { call.respond(service.health()) }
}

fun Route.syncRoutes(service: ManualSync) {
    authenticate(SESSION) {
        post("/api/system/sync") {
            service.request(call.admin())
            call.respond(HttpStatusCode.Accepted)
        }
    }
}
