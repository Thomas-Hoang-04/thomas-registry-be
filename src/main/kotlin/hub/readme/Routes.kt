package hub.readme

import hub.auth.SESSION
import hub.auth.User
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route

private const val IMAGE_CSP = "default-src 'none'; sandbox"
private const val IMAGE_CACHE = "private, max-age=31536000, immutable"

fun Route.readmeRoutes(service: ReadmeService) {
    authenticate(SESSION) {
        route("/api/readme/{name...}") {
            get { call.respond(service.readme(call.principal<User>()!!, call.repo())) }
            put {
                service.save(call.principal<User>()!!, call.repo(), call.receiveChannel())
                call.respond(HttpStatusCode.NoContent)
            }
            delete {
                service.delete(call.principal<User>()!!, call.repo())
                call.respond(HttpStatusCode.NoContent)
            }
        }
        post("/api/readme-images/{name...}") {
            call.respond(HttpStatusCode.Created, service.addImage(call.principal<User>()!!, call.repo(), call.receiveChannel()))
        }
        get("/api/readme-images/{id}") {
            val image = service.image(call.parameters["id"]!!)
            call.response.header("X-Content-Type-Options", "nosniff")
            call.response.header("Content-Security-Policy", IMAGE_CSP)
            call.response.header(HttpHeaders.CacheControl, IMAGE_CACHE)
            call.respondBytes(image.bytes, ContentType.parse(image.mediaType))
        }
    }
}

private fun ApplicationCall.repo() = parameters.getAll("name")!!.joinToString("/")
