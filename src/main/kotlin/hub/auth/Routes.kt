package hub.auth

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.plugins.doublereceive.DoubleReceive
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.request.receive
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.put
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
                when (val signIn = service.signIn(login.username, login.password)) {
                    is SignIn.Done -> {
                        call.sessions.set(SessionCookie(signIn.sessionId))
                        call.respond(HttpStatusCode.NoContent)
                    }

                    is SignIn.Pending -> {
                        call.sessions.set(MfaCookie(signIn.pendingId))
                        call.respond(LoginNext("mfa", signIn.methods))
                    }
                }
            }
        }
    }
    authenticate(SETUP) {
        post("/api/auth/logout") {
            service.signOut(call.sessions.get<SessionCookie>()!!.id)
            call.sessions.clear<SessionCookie>()
            call.respond(HttpStatusCode.NoContent)
        }
        get("/api/auth/me") { call.respond(service.me(call.principal<User>()!!)) }
    }
}

fun Route.passwordRoutes(service: PasswordService) {
    authenticate(SETUP) {
        rateLimit(SIGN_IN) {
            post("/api/auth/confirm") {
                val password = call.receive<PasswordConfirm>().password
                service.confirm(call.principal<User>()!!, call.sessions.get<SessionCookie>()!!.id, password)
                call.respond(HttpStatusCode.NoContent)
            }
        }
    }
    authenticate(SESSION) {
        rateLimit(SIGN_IN) {
            post("/api/auth/password") {
                val body = call.receive<PasswordChange>()
                val session = call.sessions.get<SessionCookie>()!!.id
                service.change(call.principal<User>()!!, session, body.currentPassword, body.newPassword)
                call.respond(HttpStatusCode.NoContent)
            }
        }
    }
}

fun Route.passkeyRoutes(service: PasskeyService) {
    route("/api/auth/passkey/login") {
        post("/options") { call.respond(service.loginOptions()) }
        post {
            call.sessions.set(SessionCookie(service.signIn(call.receiveText())))
            call.respond(HttpStatusCode.NoContent)
        }
    }
    authenticate(SETUP) {
        rateLimit(SIGN_IN) {
            route("/api/auth/confirm/passkey") {
                post("/options") { call.respond(service.loginOptions(call.principal<User>()!!.name)) }
                post {
                    service.confirm(call.principal<User>()!!, call.sessions.get<SessionCookie>()!!.id, call.receiveText())
                    call.respond(HttpStatusCode.NoContent)
                }
            }
        }
        route("/api/auth/passkey/register") {
            post("/options") {
                call.respond(service.registerOptions(call.principal<User>()!!, call.sessions.get<SessionCookie>()!!.id))
            }
            post {
                val userAgent = call.request.headers[HttpHeaders.UserAgent].orEmpty()
                call.respond(HttpStatusCode.Created, service.register(call.principal<User>()!!, call.receiveText(), userAgent))
            }
        }
        route("/api/auth/passkeys") {
            get { call.respond(service.list(call.principal<User>()!!)) }
            patch("/{id}") {
                service.rename(call.principal<User>()!!, call.parameters["id"]!!, call.receive<PasskeyName>().nickname)
                call.respond(HttpStatusCode.NoContent)
            }
            delete("/{id}") {
                service.remove(call.principal<User>()!!, call.parameters["id"]!!)
                call.respond(HttpStatusCode.NoContent)
            }
        }
    }
}

fun Route.mfaRoutes(service: MfaService) {
    authenticate(SETUP) {
        route("/api/auth/mfa") {
            get { call.respond(service.status(call.user())) }
            delete {
                service.turnOff(call.user(), call.sessionId())
                call.respond(HttpStatusCode.NoContent)
            }
            put("/default") {
                service.setDefault(call.user(), call.receive<DefaultMethod>().method)
                call.respond(HttpStatusCode.NoContent)
            }
            post("/recovery-codes") { call.respond(service.newCodes(call.user(), call.sessionId())) }
            post("/totp/setup") { call.respond(service.setUp(call.user(), call.sessionId())) }
            post("/totp/enable") { call.respond(service.enable(call.user(), call.sessionId(), call.receive<MfaCode>().code)) }
            delete("/totp") {
                service.removeTotp(call.user(), call.sessionId())
                call.respond(HttpStatusCode.NoContent)
            }
        }
    }
}

fun Route.secondStepRoutes(service: SecondStep) {
    authenticate(PENDING) {
        rateLimit(SIGN_IN) {
            route("/api/auth/mfa") {
                post("/totp") { call.signedIn(service.totp(call.user(), call.pendingId(), call.receive<MfaCode>().code)) }
                post("/recovery") { call.signedIn(service.recovery(call.user(), call.pendingId(), call.receive<MfaCode>().code)) }
                post("/passkey/options") { call.respond(service.passkeyOptions(call.user())) }
                post("/passkey") { call.signedIn(service.passkey(call.user(), call.pendingId(), call.receiveText())) }
            }
        }
    }
}

private suspend fun ApplicationCall.signedIn(sessionId: String) {
    sessions.clear<MfaCookie>()
    sessions.set(SessionCookie(sessionId))
    respond(HttpStatusCode.NoContent)
}

private fun ApplicationCall.user() = principal<User>()!!

private fun ApplicationCall.sessionId() = sessions.get<SessionCookie>()!!.id

private fun ApplicationCall.pendingId() = sessions.get<MfaCookie>()!!.id
