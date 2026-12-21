package hub.auth

import hub.accounts.Htpasswd
import hub.accounts.isSystemAccount
import hub.db.Activity
import hub.db.Db
import hub.db.Passkeys
import hub.db.Sessions
import hub.db.SystemAccounts
import hub.http.ApiException
import io.ktor.http.HttpStatusCode
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.time.Clock
import java.time.temporal.ChronoUnit

private const val SESSION_HOURS = 8L

sealed interface SignIn {
    class Done(
        val sessionId: String,
    ) : SignIn

    class Pending(
        val pendingId: String,
        val methods: List<String>,
    ) : SignIn
}

class AuthService(
    private val db: Db,
    private val htpasswd: Htpasswd,
    private val admins: Set<String>,
    private val systemAccounts: Set<String>,
    private val registryHost: String,
    private val clock: Clock,
) {
    val pending = PendingSignIns(clock)

    suspend fun signIn(
        username: String,
        password: String,
    ): SignIn {
        refuseSystem(username)
        if (!htpasswd.accepts(username, password)) {
            throw ApiException(HttpStatusCode.Unauthorized, "wrong_credentials", "Wrong username or password")
        }
        val methods = db.read { secondSteps(username) }
        if (methods.isNotEmpty()) return SignIn.Pending(pending.start(username), methods)
        return SignIn.Done(startSession(username, passwordEntered = true))
    }

    suspend fun startSession(
        username: String,
        passwordEntered: Boolean,
    ): String {
        refuseSystem(username)
        val id = newId()
        val now = clock.instant().truncatedTo(ChronoUnit.SECONDS)
        db.write {
            Sessions.insert {
                it[idHash] = sessionHash(id)
                it[Sessions.username] = username
                it[createdAt] = now.toString()
                it[expiresAt] = now.plus(SESSION_HOURS, ChronoUnit.HOURS).toString()
                it[passwordAt] = now.toString().takeIf { passwordEntered }
                it[mfaSetup] = username in admins && !twoStepOn(username)
            }
            Activity.insert {
                it[at] = now.toString()
                it[origin] = "hub"
                it[action] = "sign_in"
                it[actor] = username
            }
        }
        return id
    }

    suspend fun user(id: String): User? {
        val now = clock.instant().truncatedTo(ChronoUnit.SECONDS).toString()
        return db
            .read {
                Sessions
                    .selectAll()
                    .where { (Sessions.idHash eq sessionHash(id)) and (Sessions.expiresAt greater now) }
                    .singleOrNull()
                    ?.let {
                        val name = it[Sessions.username]
                        User(name, name in admins, it[Sessions.mfaSetup] && !twoStepOn(name))
                    }
            }?.takeIf { it.name !in systemAccounts }
    }

    fun pendingUser(id: String): User? = pending.username(id)?.let { User(it, it in admins) }

    suspend fun signOut(id: String) {
        db.write { Sessions.deleteWhere { idHash eq sessionHash(id) } }
    }

    suspend fun prune() {
        val now = clock.instant().truncatedTo(ChronoUnit.SECONDS).toString()
        db.write { Sessions.deleteWhere { expiresAt lessEq now } }
        pending.prune()
    }

    private suspend fun refuseSystem(username: String) {
        if (username in systemAccounts || db.read { isSystemAccount(username) }) {
            throw ApiException(HttpStatusCode.Forbidden, "system_account", "System accounts can't sign in to the hub")
        }
    }

    suspend fun me(user: User): Me =
        db.read {
            val passkeys = Passkeys.selectAll().where { Passkeys.username eq user.name }.count()
            val machines = SystemAccounts.selectAll().orderBy(SystemAccounts.username).map { it[SystemAccounts.username] }
            val names = systemAccounts.sorted() + machines
            Me(user.name, user.admin, passkeys.toInt(), registryHost, user.mfaSetup, twoStepOn(user.name), names)
        }
}
