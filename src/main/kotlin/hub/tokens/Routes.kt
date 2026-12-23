package hub.tokens

import hub.auth.SESSION
import hub.auth.SessionCookie
import hub.auth.User
import hub.http.TOKEN_PATH
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.UserPasswordCredential
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.basicAuthenticationCredentials
import io.ktor.server.auth.principal
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.sessions.get
import io.ktor.server.sessions.sessions

fun Route.tokenRoutes(service: TokenService) {
    get(TOKEN_PATH) {
        val basic = call.request.basicAuthenticationCredentials() ?: UserPasswordCredential("", "")
        val scopes =
            call.request.queryParameters
                .getAll("scope")
                .orEmpty()
                .flatMap { it.split(" ") }
        call.respond(service.issue(basic.name, basic.password, scopes, call.request.headers["X-Real-IP"]!!))
    }
}

fun Route.accessTokenRoutes(service: AccessTokenService) {
    authenticate(SESSION) {
        route("/api/tokens") {
            get { call.respond(service.list(call.principal<User>()!!)) }
            post {
                val session = call.sessions.get<SessionCookie>()!!.id
                call.respond(HttpStatusCode.Created, service.create(call.principal<User>()!!, session, call.receive<NewToken>()))
            }
            delete("/{id}") {
                service.revoke(call.principal<User>()!!, call.parameters["id"]!!)
                call.respond(HttpStatusCode.NoContent)
            }
        }
    }
}
