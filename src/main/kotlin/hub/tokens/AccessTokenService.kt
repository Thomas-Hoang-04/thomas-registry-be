package hub.tokens

import hub.auth.User
import hub.auth.newId
import hub.auth.requireRecentPassword
import hub.auth.sessionHash
import hub.db.AccessTokens
import hub.db.Db
import hub.http.ApiException
import io.ktor.http.HttpStatusCode
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.time.Clock
import java.time.temporal.ChronoUnit

private const val NAME_MAX = 64
private val SCOPES = setOf("read", "write")
private val EXPIRY_DAYS = 1..365

class AccessTokenService(
    private val db: Db,
    private val clock: Clock,
) {
    suspend fun list(user: User): List<AccessToken> =
        db.read {
            AccessTokens
                .selectAll()
                .where { AccessTokens.username eq user.name }
                .orderBy(AccessTokens.createdAt, SortOrder.DESC)
                .map {
                    AccessToken(
                        it[AccessTokens.id],
                        it[AccessTokens.name],
                        it[AccessTokens.scope],
                        it[AccessTokens.createdAt],
                        it[AccessTokens.expiresAt],
                        it[AccessTokens.lastUsedAt],
                        it[AccessTokens.lastUsedAddr],
                    )
                }
        }

    suspend fun create(
        user: User,
        sessionId: String,
        request: NewToken,
    ): CreatedToken {
        val expiryInvalid = request.expiresInDays != null && request.expiresInDays !in EXPIRY_DAYS
        if (request.scope !in SCOPES || expiryInvalid) {
            throw ApiException(HttpStatusCode.BadRequest, "bad_request", "Bad request")
        }
        if (request.name.length !in 1..NAME_MAX) {
            throw ApiException(HttpStatusCode.BadRequest, "token_name_invalid", "Use 1–64 characters")
        }
        if (db.read { nameTaken(user.name, request.name) }) {
            throw ApiException(HttpStatusCode.BadRequest, "token_name_taken", "You already have a token with this name")
        }
        requireRecentPassword(db, clock, sessionId)
        val now = clock.instant().truncatedTo(ChronoUnit.SECONDS)
        val created = CreatedToken(newId(), request.name, newSecret(TOKEN_PREFIX))
        db.write {
            AccessTokens.insert {
                it[id] = created.id
                it[username] = user.name
                it[name] = created.name
                it[tokenHash] = sessionHash(created.token)
                it[scope] = request.scope
                it[createdAt] = now.toString()
                it[expiresAt] = request.expiresInDays?.let { days -> now.plus(days.toLong(), ChronoUnit.DAYS).toString() }
            }
        }
        return created
    }

    suspend fun revoke(
        user: User,
        tokenId: String,
    ) {
        val removed = db.write { AccessTokens.deleteWhere { (AccessTokens.id eq tokenId) and (AccessTokens.username eq user.name) } }
        if (removed == 0) throw ApiException(HttpStatusCode.NotFound, "not_found", "No such token")
    }

    private fun nameTaken(
        username: String,
        name: String,
    ) = AccessTokens.selectAll().where { (AccessTokens.username eq username) and (AccessTokens.name eq name) }.any()
}
