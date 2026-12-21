package hub.accounts

import hub.auth.User
import hub.auth.sessionHash
import hub.db.Activity
import hub.db.Db
import hub.db.SystemAccounts
import hub.http.ApiException
import hub.tokens.SYSTEM_PREFIX
import hub.tokens.Scope
import hub.tokens.newSecret
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Clock
import java.time.temporal.ChronoUnit

private val PATTERN = Regex("[a-z0-9._/*-]+")
private val ACCESS = setOf("pull", "push")

class SystemAccountsService(
    private val db: Db,
    private val htpasswd: Htpasswd,
    private val bot: String,
    private val clock: Clock,
) {
    suspend fun add(
        admin: User,
        request: NewSystemAccount,
    ): SystemSecret {
        requireUsername(request.username)
        checkScopes(request.scopes)
        val people = htpasswd.users()
        val secret = newSecret(SYSTEM_PREFIX)
        db.write {
            if (request.username in people || request.username == bot || isSystemAccount(request.username)) throw usernameTaken()
            SystemAccounts.insert {
                it[username] = request.username
                it[description] = request.description
                it[scopes] = Json.encodeToString(request.scopes.distinct())
                it[secretHash] = sessionHash(secret)
                it[createdBy] = admin.name
                it[createdAt] = now()
            }
            record(admin, "add_system_account", request.username)
        }
        return SystemSecret(request.username, secret)
    }

    suspend fun edit(
        admin: User,
        username: String,
        request: SystemAccountEdit,
    ) {
        checkScopes(request.scopes)
        change(admin, username, "edit_system_account") {
            SystemAccounts.update({ SystemAccounts.username eq username }) {
                it[description] = request.description
                it[scopes] = Json.encodeToString(request.scopes.distinct())
            }
        }
    }

    suspend fun rotate(
        admin: User,
        username: String,
    ): SystemSecret {
        val secret = newSecret(SYSTEM_PREFIX)
        change(admin, username, "rotate_system_secret") {
            SystemAccounts.update({ SystemAccounts.username eq username }) { it[secretHash] = sessionHash(secret) }
        }
        return SystemSecret(username, secret)
    }

    suspend fun remove(
        admin: User,
        username: String,
    ) {
        change(admin, username, "remove_system_account") { SystemAccounts.deleteWhere { SystemAccounts.username eq username } }
    }

    private suspend fun change(
        admin: User,
        username: String,
        action: String,
        write: () -> Int,
    ) {
        if (username == bot) throw ApiException(HttpStatusCode.Forbidden, "protected_account", "This account can't be changed here")
        db.write {
            if (write() == 0) throw ApiException(HttpStatusCode.NotFound, "not_found", "No such account")
            record(admin, action, username)
        }
    }

    private fun record(
        admin: User,
        action: String,
        username: String,
    ) {
        Activity.insert {
            it[at] = now()
            it[origin] = "hub"
            it[Activity.action] = action
            it[actor] = admin.name
            it[target] = username
        }
    }

    private fun now() = clock.instant().truncatedTo(ChronoUnit.SECONDS).toString()
}

private fun checkScopes(scopes: List<Scope>) {
    if (scopes.any { it.access !in ACCESS }) throw ApiException(HttpStatusCode.BadRequest, "bad_request", "Bad request")
    if (scopes.isEmpty() || scopes.any { !PATTERN.matches(it.pattern) }) {
        throw ApiException(HttpStatusCode.BadRequest, "scope_invalid", "Add at least one repository pattern")
    }
}
