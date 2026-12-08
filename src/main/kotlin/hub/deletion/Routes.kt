package hub.deletion

import hub.auth.SESSION
import hub.auth.User
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete

fun Route.deletionRoutes(service: DeletionService) {
    authenticate(SESSION) {
        delete("/api/tags/{name...}") {
            service.removeTag(call.principal<User>()!!, call.repo(), call.query("tag"))
            call.respond(HttpStatusCode.NoContent)
        }
        delete("/api/images/{name...}") {
            val expect = call.query("expect").split(",").toSet()
            service.deleteImage(call.principal<User>()!!, call.repo(), call.query("digest"), expect)
            call.respond(HttpStatusCode.NoContent)
        }
    }
}

private fun ApplicationCall.repo() = parameters.getAll("name")!!.joinToString("/")

private fun ApplicationCall.query(name: String) =
    request.queryParameters[name]?.takeIf { it.isNotEmpty() } ?: throw BadRequestException("Missing $name")
