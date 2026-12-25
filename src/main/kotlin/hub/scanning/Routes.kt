package hub.scanning

import hub.auth.SESSION
import hub.auth.User
import hub.auth.admin
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route

fun Route.scanRoutes(service: ScanService) {
    authenticate(SESSION) {
        route("/api/scans") {
            get {
                call.admin()
                call.respond(service.status())
            }
            route("/{name...}") {
                get {
                    call.respond(service.scan(call.name(), call.query("digest") ?: throw BadRequestException("Missing digest")))
                }
                post {
                    val digest = call.query("digest")
                    val tag = call.query("tag")
                    if ((digest == null) == (tag == null)) throw BadRequestException("Send a digest or a tag")
                    service.request(call.principal<User>()!!, call.name(), digest.orEmpty(), tag.orEmpty())
                    call.respond(HttpStatusCode.Accepted)
                }
            }
        }
    }
}

private fun ApplicationCall.name() = parameters.getAll("name")!!.joinToString("/")

private fun ApplicationCall.query(name: String) = request.queryParameters[name]?.takeIf { it.isNotEmpty() }
