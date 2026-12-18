package hub.accounts

import hub.auth.SESSION
import hub.auth.admin
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route

fun Route.accountRoutes(service: AccountsService) {
    authenticate(SESSION) {
        route("/api/accounts") {
            get { call.respond(service.list(call.admin())) }
            post {
                val admin = call.admin()
                call.respond(HttpStatusCode.Created, service.add(admin, call.receive<NewAccount>().username))
            }
            post("/{username}/password") {
                val admin = call.admin()
                val body = call.receive<ResetRequest>()
                call.respond(service.reset(admin, call.parameters["username"]!!, body.removePasskeys, body.removeTokens))
            }
            post("/{username}/mfa-reset") {
                val admin = call.admin()
                service.resetMfa(admin, call.parameters["username"]!!, call.receive<MfaReset>().removePasskeys)
                call.respond(HttpStatusCode.NoContent)
            }
            delete("/{username}") {
                service.remove(call.admin(), call.parameters["username"]!!)
                call.respond(HttpStatusCode.NoContent)
            }
        }
    }
}

fun Route.systemAccountRoutes(service: SystemAccountsService) {
    authenticate(SESSION) {
        route("/api/system-accounts") {
            post {
                val admin = call.admin()
                call.respond(HttpStatusCode.Created, service.add(admin, call.receive<NewSystemAccount>()))
            }
            put("/{username}") {
                val admin = call.admin()
                service.edit(admin, call.parameters["username"]!!, call.receive<SystemAccountEdit>())
                call.respond(HttpStatusCode.NoContent)
            }
            post("/{username}/secret") { call.respond(service.rotate(call.admin(), call.parameters["username"]!!)) }
            delete("/{username}") {
                service.remove(call.admin(), call.parameters["username"]!!)
                call.respond(HttpStatusCode.NoContent)
            }
        }
    }
}
