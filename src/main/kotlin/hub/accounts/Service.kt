package hub.accounts

import hub.auth.User
import hub.auth.dropSpareCodes
import hub.auth.removeTwoStep
import hub.db.AccessTokens
import hub.db.Activity
import hub.db.Db
import hub.db.Passkeys
import hub.db.Sessions
import hub.db.rows
import hub.http.ApiException
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import java.time.Clock
import java.time.temporal.ChronoUnit

private const val ADMIN = "admin"
private const val MEMBER = "member"
private const val SYSTEM = "system"
private val ROLE_ORDER = listOf(ADMIN, MEMBER, SYSTEM)
private val USERNAME = Regex("[a-z0-9_-]{3,32}")

private const val STATS =
    """
    SELECT u.value,
      (SELECT COUNT(*) FROM passkeys WHERE username = u.value),
      (SELECT COUNT(*) FROM repo_images WHERE pushed_by = u.value),
      (SELECT MAX(at) FROM activity WHERE source = 'hub' AND action = 'sign_in' AND actor = u.value
         AND at >= coalesce((SELECT MAX(at) FROM activity WHERE source = 'hub' AND action = 'add_account' AND target = u.value), ''))
    FROM json_each(?) u
    """

class AccountsService(
    private val db: Db,
    private val htpasswd: Htpasswd,
    private val admins: Set<String>,
    private val bot: String,
    private val clock: Clock,
) {
    suspend fun list(me: User): List<Account> {
        val names = htpasswd.users()
        return db
            .read {
                rows(STATS, Json.encodeToString(names)) {
                    val name = it.getString(1)
                    Account(name, role(name), it.getInt(2), it.getInt(3), it.getString(4), canReset(me, name), canRemove(name))
                }
            }.sortedWith(compareBy({ ROLE_ORDER.indexOf(it.role) }, { it.username }))
    }

    suspend fun add(
        admin: User,
        username: String,
    ): AccountPassword {
        if (!USERNAME.matches(username)) {
            throw ApiException(HttpStatusCode.BadRequest, "invalid_username", "Use 3–32 lowercase letters, digits, - or _")
        }
        val password = newPassword()
        htpasswd.update { lines ->
            if (username in lines) throw ApiException(HttpStatusCode.Conflict, "username_taken", "That username is taken")
            lines[username] = bcrypt(password)
        }
        db.write { record(admin, "add_account", username) }
        return AccountPassword(username, password)
    }

    suspend fun reset(
        admin: User,
        username: String,
        removePasskeys: Boolean,
        removeTokens: Boolean,
    ): AccountPassword {
        val password = newPassword()
        htpasswd.update { lines ->
            if (username !in lines) throw notFound()
            if (!canReset(admin, username)) throw protected()
            lines[username] = bcrypt(password)
        }
        db.write {
            Sessions.deleteWhere { Sessions.username eq username }
            if (removePasskeys) Passkeys.deleteWhere { Passkeys.username eq username }
            if (removeTokens) AccessTokens.deleteWhere { AccessTokens.username eq username }
            dropSpareCodes(username)
            record(admin, "reset_password", username)
        }
        return AccountPassword(username, password)
    }

    suspend fun resetMfa(
        admin: User,
        username: String,
        removePasskeys: Boolean,
    ) {
        if (username !in htpasswd.users()) throw notFound()
        if (!canReset(admin, username)) throw protected()
        db.write {
            Sessions.deleteWhere { Sessions.username eq username }
            if (removePasskeys) Passkeys.deleteWhere { Passkeys.username eq username }
            removeTwoStep(username)
            record(admin, "reset_mfa", username)
        }
    }

    suspend fun remove(
        admin: User,
        username: String,
    ) {
        htpasswd.update { lines ->
            if (username !in lines) throw notFound()
            if (!canRemove(username)) throw protected()
            lines.remove(username)
        }
        db.write {
            Sessions.deleteWhere { Sessions.username eq username }
            Passkeys.deleteWhere { Passkeys.username eq username }
            AccessTokens.deleteWhere { AccessTokens.username eq username }
            removeTwoStep(username)
            record(admin, "remove_account", username)
        }
    }

    private fun role(name: String) =
        when (name) {
            bot -> SYSTEM
            in admins -> ADMIN
            else -> MEMBER
        }

    private fun canReset(
        me: User,
        name: String,
    ) = name != bot && name != me.name

    private fun canRemove(name: String) = role(name) == MEMBER

    private fun record(
        admin: User,
        action: String,
        username: String,
    ) {
        Activity.insert {
            it[at] = clock.instant().truncatedTo(ChronoUnit.SECONDS).toString()
            it[origin] = "hub"
            it[Activity.action] = action
            it[actor] = admin.name
            it[target] = username
        }
    }

    private fun notFound() = ApiException(HttpStatusCode.NotFound, "not_found", "No such account")

    private fun protected() = ApiException(HttpStatusCode.Forbidden, "protected_account", "This account can't be changed here")
}
