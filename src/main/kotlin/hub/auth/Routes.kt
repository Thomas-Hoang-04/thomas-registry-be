package hub.auth

import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.plugins.doublereceive.DoubleReceive
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.sessions.clear
import io.ktor.server.sessions.get
import io.ktor.server.sessions.sessions
import io.ktor.server.sessions.set

fun Route.authRoutes(service: AuthService) {
    rateLimit(SIGN_IN) {
        route("/api/auth/login") {
            install(DoubleReceive)
            post {
                val login = call.receive<LoginRequest>()
                call.sessions.set(SessionCookie(service.signIn(login.username, login.password)))
                call.respond(HttpStatusCode.NoContent)
            }
        }
    }
    authenticate(SESSION) {
        post("/api/auth/logout") {
            service.signOut(call.sessions.get<SessionCookie>()!!.id)
            call.sessions.clear<SessionCookie>()
            call.respond(HttpStatusCode.NoContent)
        }
        get("/api/auth/me") { call.respond(service.me(call.principal<User>()!!)) }
    }
}

fun Route.passwordRoutes(service: PasswordService) {
    authenticate(SESSION) {
        rateLimit(SIGN_IN) {
            post("/api/auth/confirm") {
                val password = call.receive<PasswordConfirm>().password
                service.confirm(call.principal<User>()!!, call.sessions.get<SessionCookie>()!!.id, password)
                call.respond(HttpStatusCode.NoContent)
            }
            post("/api/auth/password") {
                val body = call.receive<PasswordChange>()
                val session = call.sessions.get<SessionCookie>()!!.id
                service.change(call.principal<User>()!!, session, body.currentPassword, body.newPassword)
                call.respond(HttpStatusCode.NoContent)
            }
        }
    }
}
