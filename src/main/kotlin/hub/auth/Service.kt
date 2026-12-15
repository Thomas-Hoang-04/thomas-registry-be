package hub.auth

import hub.db.Activity
import hub.db.Db
import hub.db.Passkeys
import hub.db.Sessions
import hub.http.ApiException
import hub.registry.RegistryClient
import io.ktor.http.HttpStatusCode
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.security.SecureRandom
import java.time.Clock
import java.time.temporal.ChronoUnit

private const val ID_BYTES = 32
private const val SESSION_HOURS = 8L

class AuthService(
    private val db: Db,
    private val registry: RegistryClient,
    private val admins: Set<String>,
    private val systemAccounts: Set<String>,
    private val registryHost: String,
    private val clock: Clock,
) {
    private val random = SecureRandom()

    suspend fun signIn(
        username: String,
        password: String,
    ): String {
        refuseSystem(username)
        if (!registry.accepts(username, password)) {
            throw ApiException(HttpStatusCode.Unauthorized, "wrong_credentials", "Wrong username or password")
        }
        return startSession(username, passwordEntered = true)
    }

    suspend fun startSession(
        username: String,
        passwordEntered: Boolean,
    ): String {
        refuseSystem(username)
        val id = ByteArray(ID_BYTES).also(random::nextBytes).toHexString()
        val now = clock.instant().truncatedTo(ChronoUnit.SECONDS)
        db.write {
            Sessions.insert {
                it[idHash] = sessionHash(id)
                it[Sessions.username] = username
                it[createdAt] = now.toString()
                it[expiresAt] = now.plus(SESSION_HOURS, ChronoUnit.HOURS).toString()
                it[passwordAt] = now.toString().takeIf { passwordEntered }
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
                    ?.get(Sessions.username)
            }?.takeIf { it !in systemAccounts }
            ?.let { User(it, it in admins) }
    }

    suspend fun signOut(id: String) {
        db.write { Sessions.deleteWhere { idHash eq sessionHash(id) } }
    }

    suspend fun prune() {
        val now = clock.instant().truncatedTo(ChronoUnit.SECONDS).toString()
        db.write { Sessions.deleteWhere { expiresAt lessEq now } }
    }

    private fun refuseSystem(username: String) {
        if (username in systemAccounts) {
            throw ApiException(HttpStatusCode.Forbidden, "system_account", "System accounts can't sign in to the hub")
        }
    }

    suspend fun me(user: User): Me {
        val passkeys = db.read { Passkeys.selectAll().where { Passkeys.username eq user.name }.count() }
        return Me(user.name, user.admin, passkeys.toInt(), registryHost)
    }
}
