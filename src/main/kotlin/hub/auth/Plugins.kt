package hub.auth

import hub.http.ApiException
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.principal
import io.ktor.server.auth.session
import io.ktor.server.plugins.ratelimit.RateLimit
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.request.receive
import io.ktor.server.sessions.SessionTransportTransformerEncrypt
import io.ktor.server.sessions.Sessions
import io.ktor.server.sessions.cookie
import kotlin.time.Duration.Companion.seconds

const val SESSION = "session"
val SIGN_IN = RateLimitName("sign-in")
private const val COOKIE = "__Host-session"
private const val SIGN_IN_LIMIT = 5
private const val SIGN_IN_WINDOW_SECONDS = 60

fun Application.authPlugins(
    signKey: String,
    encryptKey: String,
    service: AuthService,
) {
    install(Sessions) {
        cookie<SessionCookie>(COOKIE) {
            cookie.path = "/"
            cookie.httpOnly = true
            cookie.secure = true
            cookie.maxAgeInSeconds = null
            cookie.extensions["SameSite"] = "Strict"
            transform(SessionTransportTransformerEncrypt(encryptKey.hexToByteArray(), signKey.hexToByteArray()))
        }
    }
    install(Authentication) {
        session<SessionCookie>(SESSION) {
            validate { service.user(it.id) }
            challenge { throw ApiException(HttpStatusCode.Unauthorized, "not_signed_in", "Sign in first") }
        }
    }
    install(RateLimit) {
        register(SIGN_IN) {
            rateLimiter(limit = SIGN_IN_LIMIT, refillPeriod = SIGN_IN_WINDOW_SECONDS.seconds)
            requestKey { call ->
                val username = call.principal<User>()?.name ?: call.receive<LoginRequest>().username
                "${call.request.headers["X-Real-IP"]} $username"
            }
        }
    }
}
