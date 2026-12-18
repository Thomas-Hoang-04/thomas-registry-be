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
                val removePasskeys = call.receive<ResetRequest>().removePasskeys
                call.respond(service.reset(admin, call.parameters["username"]!!, removePasskeys))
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
