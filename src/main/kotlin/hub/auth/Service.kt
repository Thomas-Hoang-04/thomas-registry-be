package hub.auth

import hub.db.Activity
import hub.db.Db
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
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.temporal.ChronoUnit

private const val ID_BYTES = 32
private const val SESSION_HOURS = 8L

class AuthService(
    private val db: Db,
    private val registry: RegistryClient,
    private val admins: Set<String>,
    private val registryHost: String,
    private val clock: Clock,
) {
    private val random = SecureRandom()

    suspend fun signIn(
        username: String,
        password: String,
    ): String {
        if (!registry.accepts(username, password)) {
            throw ApiException(HttpStatusCode.Unauthorized, "wrong_credentials", "Wrong username or password")
        }
        val id = ByteArray(ID_BYTES).also(random::nextBytes).toHexString()
        val now = clock.instant().truncatedTo(ChronoUnit.SECONDS)
        db.write {
            Sessions.insert {
                it[idHash] = hash(id)
                it[Sessions.username] = username
                it[createdAt] = now.toString()
                it[expiresAt] = now.plus(SESSION_HOURS, ChronoUnit.HOURS).toString()
                it[passwordAt] = now.toString()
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
                    .where { (Sessions.idHash eq hash(id)) and (Sessions.expiresAt greater now) }
                    .singleOrNull()
                    ?.get(Sessions.username)
            }?.let { User(it, it in admins) }
    }

    suspend fun signOut(id: String) {
        db.write { Sessions.deleteWhere { idHash eq hash(id) } }
    }

    suspend fun prune() {
        val now = clock.instant().truncatedTo(ChronoUnit.SECONDS).toString()
        db.write { Sessions.deleteWhere { expiresAt lessEq now } }
    }

    fun me(user: User) = Me(user.name, user.admin, 0, registryHost)

    private fun hash(id: String) = MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).toHexString()
}
