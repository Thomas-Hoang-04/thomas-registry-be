package hub.auth

import hub.db.Db
import hub.db.Sessions
import hub.http.ApiException
import io.ktor.http.HttpStatusCode
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit

private const val PASSWORD_MINUTES = 5L

suspend fun requireRecentPassword(
    db: Db,
    clock: Clock,
    sessionId: String,
) {
    val session = sessionHash(sessionId)
    val passwordAt = db.read { Sessions.selectAll().where { Sessions.idHash eq session }.single()[Sessions.passwordAt] }
    val cutoff = clock.instant().minus(PASSWORD_MINUTES, ChronoUnit.MINUTES)
    if (passwordAt == null || Instant.parse(passwordAt) < cutoff) {
        throw ApiException(HttpStatusCode.Forbidden, "password_required", "Enter your password first")
    }
}
