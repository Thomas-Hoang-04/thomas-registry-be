package hub.tokens

import hub.accounts.Htpasswd
import hub.auth.sessionHash
import hub.auth.twoStepOn
import hub.db.AccessTokens
import hub.db.Db
import hub.db.SystemAccounts
import hub.http.RegistryRefusal
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.ConcurrentHashMap

private const val CACHE_MINUTES = 5L
private const val TOKEN_PREFIX = "thub_"
private const val SYSTEM_PREFIX = "thub_sys_"
private const val WRONG = "Wrong username, password or token"
private const val TOO_MANY = "Too many failed sign-ins. Wait a minute."
private val PULL = listOf("pull")
private val PUSH = listOf("pull", "push")

private typealias Grant = (String) -> List<String>

class TokenService(
    private val db: Db,
    private val htpasswd: Htpasswd,
    private val signer: TokenSigner,
    private val systemAccounts: Set<String>,
    private val hubHost: String,
    private val clock: Clock,
) {
    private val verified = ConcurrentHashMap<String, Instant>()
    private val failures = Failures(clock)

    suspend fun issue(
        username: String,
        secret: String,
        scopes: List<String>,
        addr: String,
    ): RegistryToken {
        if (failures.blocked(addr)) throw RegistryRefusal(HttpStatusCode.TooManyRequests, "TOOMANYREQUESTS", TOO_MANY)
        val grant = grant(username, secret, addr) ?: refuse(addr, WRONG)
        val token = signer.sign(username, scopes.mapNotNull { granted(it, grant) })
        return RegistryToken(token, token, TOKEN_SECONDS, now())
    }

    fun prune() {
        val now = clock.instant()
        verified.values.removeIf { it <= now }
        failures.prune()
    }

    private suspend fun grant(
        username: String,
        secret: String,
        addr: String,
    ): Grant? =
        when {
            secret.startsWith(SYSTEM_PREFIX) -> systemGrant(username, secret)
            secret.startsWith(TOKEN_PREFIX) -> tokenGrant(username, secret, addr)
            else -> passwordGrant(username, secret, addr)
        }

    private suspend fun passwordGrant(
        username: String,
        password: String,
        addr: String,
    ): Grant? {
        if (username in systemAccounts || !passwordRight(username, password)) return null
        if (db.read { twoStepOn(username) }) refuse(addr, "Two-step sign-in is on. Use an access token from $hubHost")
        return { PUSH }
    }

    private suspend fun passwordRight(
        username: String,
        password: String,
    ): Boolean {
        val key = sessionHash("$username:$password")
        if ((verified[key] ?: Instant.MIN) > clock.instant()) return true
        val right = htpasswd.accepts(username, password)
        if (right) verified[key] = clock.instant().plus(CACHE_MINUTES, ChronoUnit.MINUTES)
        return right
    }

    private suspend fun tokenGrant(
        username: String,
        token: String,
        addr: String,
    ): Grant? {
        val now = now()
        val scope =
            db.write {
                val live = AccessTokens.expiresAt.isNull() or (AccessTokens.expiresAt greater now)
                val row =
                    AccessTokens
                        .selectAll()
                        .where { (AccessTokens.tokenHash eq sessionHash(token)) and (AccessTokens.username eq username) and live }
                        .singleOrNull()
                if (row != null) {
                    AccessTokens.update({ AccessTokens.id eq row[AccessTokens.id] }) {
                        it[lastUsedAt] = now
                        it[lastUsedAddr] = addr
                    }
                }
                row?.get(AccessTokens.scope)
            } ?: return null
        val actions = if (scope == "write") PUSH else PULL
        return { actions }
    }

    private suspend fun systemGrant(
        username: String,
        secret: String,
    ): Grant? {
        val now = now()
        val scopes =
            db.write {
                val mine = (SystemAccounts.secretHash eq sessionHash(secret)) and (SystemAccounts.username eq username)
                val found =
                    SystemAccounts
                        .selectAll()
                        .where { mine }
                        .singleOrNull()
                        ?.get(SystemAccounts.scopes)
                if (found != null) SystemAccounts.update({ SystemAccounts.username eq username }) { it[lastUsedAt] = now }
                found
            } ?: return null
        val list = Json.decodeFromString<List<Scope>>(scopes)
        return { repo -> list.filter { glob(it.pattern).matches(repo) }.flatMap { if (it.access == "push") PUSH else PULL }.distinct() }
    }

    private fun refuse(
        addr: String,
        message: String,
    ): Nothing {
        failures.add(addr)
        throw RegistryRefusal(HttpStatusCode.Unauthorized, "UNAUTHORIZED", message)
    }

    private fun now() = clock.instant().truncatedTo(ChronoUnit.SECONDS).toString()
}

private fun granted(
    scope: String,
    grant: Grant,
): Access? {
    val type = scope.substringBefore(":")
    val name = scope.substringAfter(":").substringBeforeLast(":")
    val allowed = grant(name)
    val actions = scope.substringAfterLast(":").split(",").filter { it in allowed }
    return Access(type, name, actions).takeIf { type == "repository" && actions.isNotEmpty() }
}

private fun glob(pattern: String) = Regex(pattern.split("*").joinToString(".*") { Regex.escape(it) })
