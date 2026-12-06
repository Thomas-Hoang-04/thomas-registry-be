package hub.auth

import hub.accounts.Htpasswd
import hub.accounts.bcrypt
import hub.db.Activity
import hub.db.Db
import hub.db.Sessions
import hub.http.ApiException
import hub.registry.RegistryClient
import io.ktor.http.HttpStatusCode
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Clock
import java.time.temporal.ChronoUnit

private const val WRONG_PASSWORD_LIMIT = 5
private val NEW_PASSWORD = Regex("[ -~]{12,72}")

class PasswordService(
    private val db: Db,
    private val registry: RegistryClient,
    private val htpasswd: Htpasswd,
    private val clock: Clock,
) {
    suspend fun confirm(
        user: User,
        sessionId: String,
        password: String,
    ) {
        verify(user, sessionId, password)
        val session = sessionHash(sessionId)
        db.write { Sessions.update({ Sessions.idHash eq session }) { it[passwordAt] = now() } }
    }

    suspend fun change(
        user: User,
        sessionId: String,
        currentPassword: String,
        newPassword: String,
    ) {
        if (!NEW_PASSWORD.matches(newPassword)) {
            throw ApiException(HttpStatusCode.BadRequest, "password_invalid", "Use 12–72 printable ASCII characters")
        }
        verify(user, sessionId, currentPassword)
        val hash = bcrypt(newPassword)
        htpasswd.update { it[user.name] = hash }
        val session = sessionHash(sessionId)
        db.write {
            Sessions.deleteWhere { (username eq user.name) and (idHash neq session) }
            Activity.insert {
                it[at] = now()
                it[origin] = "hub"
                it[action] = "change_password"
                it[actor] = user.name
                it[target] = user.name
            }
        }
    }

    private suspend fun verify(
        user: User,
        sessionId: String,
        password: String,
    ) {
        if (registry.accepts(user.name, password)) return
        val session = sessionHash(sessionId)
        val ended =
            db.write {
                Sessions.update({ Sessions.idHash eq session }) { it[wrongPasswords] = wrongPasswords + 1 }
                val wrong = Sessions.selectAll().where { Sessions.idHash eq session }.single()[Sessions.wrongPasswords]
                if (wrong >= WRONG_PASSWORD_LIMIT) Sessions.deleteWhere { idHash eq session }
                wrong >= WRONG_PASSWORD_LIMIT
            }
        if (ended) throw ApiException(HttpStatusCode.Unauthorized, "not_signed_in", "Signed out after five wrong passwords")
        throw ApiException(HttpStatusCode.Forbidden, "wrong_password", "Current password is wrong")
    }

    private fun now() = clock.instant().truncatedTo(ChronoUnit.SECONDS).toString()
}
