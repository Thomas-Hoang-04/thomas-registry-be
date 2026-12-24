package hub.retention

import hub.auth.SESSION
import hub.auth.admin
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route

fun Route.retentionRoutes(service: RetentionService) {
    authenticate(SESSION) {
        route("/api/retention") {
            get {
                call.admin()
                call.respond(service.rules())
            }
            route("/{name...}") {
                put {
                    service.save(call.admin(), call.name(), call.receive<RuleBody>())
                    call.respond(HttpStatusCode.NoContent)
                }
                delete {
                    call.admin()
                    service.delete(call.name())
                    call.respond(HttpStatusCode.NoContent)
                }
            }
        }
        post("/api/retention-preview/{name...}") {
            call.admin()
            call.respond(service.preview(call.name(), call.receive<RuleBody>()))
        }
    }
}

fun Route.retentionRunRoutes(start: () -> Unit) {
    authenticate(SESSION) {
        post("/api/system/retention-run") {
            call.admin()
            start()
            call.respond(HttpStatusCode.Accepted)
        }
    }
}

private fun ApplicationCall.name() =
    parameters
        .getAll("name")
        .orEmpty()
        .filter { it.isNotEmpty() }
        .joinToString("/")
        .ifEmpty { throw BadRequestException("Missing name") }
