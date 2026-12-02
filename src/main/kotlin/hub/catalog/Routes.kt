package hub.catalog

import hub.auth.SESSION
import hub.auth.User
import io.ktor.http.Parameters
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

private const val PAGE_SIZE = 20
private const val DEFAULT_SORT = "pushed"

fun Route.catalogRoutes(service: CatalogService) {
    authenticate(SESSION) {
        get("/api/repos") {
            val query = call.request.queryParameters
            call.respond(
                service.repos(
                    query["q"].orEmpty(),
                    query["sort"] ?: DEFAULT_SORT,
                    query.int("page") ?: 1,
                    query.int("size") ?: PAGE_SIZE,
                ),
            )
        }
        get("/api/repos/{name...}") {
            call.respond(service.repo(call.parameters.getAll("name")!!.joinToString("/"), call.principal<User>()!!))
        }
    }
}

fun Route.imageRoutes(service: ImageService) {
    authenticate(SESSION) {
        get("/api/images/{name...}") {
            val ref = call.request.queryParameters["ref"]?.takeIf { it.isNotEmpty() } ?: throw BadRequestException("Missing ref")
            call.respond(service.image(call.parameters.getAll("name")!!.joinToString("/"), ref, call.principal<User>()!!))
        }
    }
}

fun Route.overviewRoutes(service: OverviewService) {
    authenticate(SESSION) {
        get("/api/overview") {
            call.respond(service.overview())
        }
    }
}

private fun Parameters.int(name: String) = get(name)?.let { it.toIntOrNull() ?: throw BadRequestException("Bad $name") }
