package hub.tokens

import io.ktor.server.auth.UserPasswordCredential
import io.ktor.server.auth.basicAuthenticationCredentials
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

fun Route.tokenRoutes(service: TokenService) {
    get("/api/registry/token") {
        val basic = call.request.basicAuthenticationCredentials() ?: UserPasswordCredential("", "")
        val scopes =
            call.request.queryParameters
                .getAll("scope")
                .orEmpty()
                .flatMap { it.split(" ") }
        call.respond(service.issue(basic.name, basic.password, scopes, call.request.headers["X-Real-IP"]!!))
    }
}
