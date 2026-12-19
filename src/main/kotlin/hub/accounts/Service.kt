package hub.accounts

import hub.auth.User
import hub.auth.dropSpareCodes
import hub.auth.removeTwoStep
import hub.auth.twoStepOn
import hub.db.AccessTokens
import hub.db.Activity
import hub.db.Db
import hub.db.Passkeys
import hub.db.Sessions
import hub.db.SystemAccounts
import hub.db.rows
import hub.http.ApiException
import hub.tokens.Scope
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.time.Clock
import java.time.temporal.ChronoUnit

private const val ADMIN = "admin"
private const val MEMBER = "member"
private const val SYSTEM = "system"
private val ROLE_ORDER = listOf(ADMIN, MEMBER, SYSTEM)

private const val STATS =
    """
    SELECT u.value,
      (SELECT COUNT(*) FROM passkeys WHERE username = u.value),
      (SELECT COUNT(*) FROM repo_images WHERE pushed_by = u.value),
      (SELECT MAX(at) FROM activity WHERE source = 'hub' AND action = 'sign_in' AND actor = u.value
         AND at >= coalesce((SELECT MAX(at) FROM activity WHERE source = 'hub' AND action = 'add_account' AND target = u.value), ''))
    FROM json_each(?) u
    """

private class Stats(
    val name: String,
    val passkeys: Int,
    val images: Int,
    val lastSignIn: String?,
)

class AccountsService(
    private val db: Db,
    private val htpasswd: Htpasswd,
    private val admins: Set<String>,
    private val bot: String,
    private val clock: Clock,
) {
    suspend fun list(me: User): List<Account> {
        val people = htpasswd.users() - bot
        return db
            .read {
                val machines = SystemAccounts.selectAll().associateBy { it[SystemAccounts.username] }
                val names =
                    buildList {
                        addAll(people)
                        add(this@AccountsService.bot)
                        addAll(machines.keys)
                    }
                val stats = rows(STATS, Json.encodeToString(names)) { Stats(it.getString(1), it.getInt(2), it.getInt(3), it.getString(4)) }
                stats.map { account(me, it, machines[it.name]) }
            }.sortedWith(compareBy({ ROLE_ORDER.indexOf(it.role) }, { it.username != bot }, { it.username }))
    }

    suspend fun add(
        admin: User,
        username: String,
    ): AccountPassword {
        requireUsername(username)
        val password = newPassword()
        val machine = db.read { isSystemAccount(username) }
        htpasswd.update { lines ->
            if (username in lines || username == bot || machine) throw usernameTaken()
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

    private fun account(
        me: User,
        stats: Stats,
        machine: ResultRow?,
    ): Account {
        val name = stats.name
        val system = machine != null || name == bot
        return Account(
            name,
            role(name, system),
            if (system) null else twoStep(name),
            machine?.get(SystemAccounts.description),
            machine?.get(SystemAccounts.scopes)?.let { Json.decodeFromString<List<Scope>>(it) },
            machine?.get(SystemAccounts.lastUsedAt),
            machine?.get(SystemAccounts.createdBy),
            stats.passkeys,
            stats.images,
            stats.lastSignIn,
            canReset(me, name),
            canRemove(name, system),
        )
    }

    private fun role(
        name: String,
        system: Boolean = false,
    ) = when {
        system || name == bot -> SYSTEM
        name in admins -> ADMIN
        else -> MEMBER
    }

    private fun twoStep(name: String) =
        when {
            twoStepOn(name) -> "on"
            name in admins -> "required"
            else -> "off"
        }

    private fun canReset(
        me: User,
        name: String,
    ) = name != bot && name != me.name

    private fun canRemove(
        name: String,
        system: Boolean = false,
    ) = if (system) name != bot else role(name) == MEMBER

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
