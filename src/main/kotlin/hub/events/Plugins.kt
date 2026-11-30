package hub.events

import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.UserIdPrincipal
import io.ktor.server.auth.bearer
import java.security.MessageDigest

const val EVENTS = "events"

fun Application.eventPlugins(token: String) {
    install(Authentication) {
        bearer(EVENTS) {
            authenticate { sent ->
                UserIdPrincipal("registry").takeIf { MessageDigest.isEqual(sent.token.toByteArray(), token.toByteArray()) }
            }
        }
    }
}
