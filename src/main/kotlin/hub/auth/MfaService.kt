package hub.auth

import hub.db.Db
import hub.db.MfaRecoveryCodes
import hub.db.MfaTotp
import hub.db.Passkeys
import hub.http.ApiException
import io.ktor.http.HttpStatusCode
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Clock
import java.time.temporal.ChronoUnit
import java.util.concurrent.ConcurrentHashMap

class MfaService(
    private val db: Db,
    private val sealer: Sealer,
    private val clock: Clock,
) {
    private val pending = ConcurrentHashMap<String, ByteArray>()

    suspend fun status(user: User): Mfa =
        db.read {
            val name = user.name
            Mfa(
                enabled = twoStepOn(name),
                required = user.admin,
                totpSince =
                    MfaTotp
                        .selectAll()
                        .where { MfaTotp.username eq name }
                        .singleOrNull()
                        ?.get(MfaTotp.createdAt),
                passkeyCount =
                    Passkeys
                        .selectAll()
                        .where { Passkeys.username eq name }
                        .count()
                        .toInt(),
                recoveryCodesLeft =
                    MfaRecoveryCodes
                        .selectAll()
                        .where { (MfaRecoveryCodes.username eq name) and MfaRecoveryCodes.usedAt.isNull() }
                        .count()
                        .toInt(),
                defaultMethod = secondSteps(name).firstOrNull(),
            )
        }

    suspend fun setUp(
        user: User,
        sessionId: String,
    ): TotpSetup {
        requireRecentPassword(db, clock, sessionId)
        val secret = newTotpSecret()
        pending[user.name] = secret
        return TotpSetup(base32(secret), totpUri(user.name, secret))
    }

    suspend fun enable(
        user: User,
        sessionId: String,
        code: String,
    ): NewCodes {
        requireRecentPassword(db, clock, sessionId)
        val now = clock.instant()
        val (secret, step) =
            pending[user.name]?.let { secret -> totpStep(secret, code, now)?.let { secret to it } }
                ?: throw ApiException(HttpStatusCode.BadRequest, "mfa_failed", "That code didn't work")
        val codes =
            db.write {
                val wasOn = twoStepOn(user.name)
                MfaTotp.deleteWhere { username eq user.name }
                MfaTotp.insert {
                    it[username] = user.name
                    it[secretEnc] = sealer.seal(secret)
                    it[lastStep] = step
                    it[createdAt] = now.truncatedTo(ChronoUnit.SECONDS).toString()
                }
                if (wasOn) null else replaceCodes(user.name)
            }
        pending.remove(user.name)
        return NewCodes(codes)
    }

    suspend fun removeTotp(
        user: User,
        sessionId: String,
    ) {
        requireRecentPassword(db, clock, sessionId)
        db.write {
            MfaTotp.deleteWhere { username eq user.name }
            factorRemoved(user)
        }
    }

    suspend fun newCodes(
        user: User,
        sessionId: String,
    ): NewCodes {
        requireRecentPassword(db, clock, sessionId)
        return NewCodes(db.write { replaceCodes(user.name) })
    }

    suspend fun setDefault(
        user: User,
        method: String,
    ) {
        db.write {
            if (method !in factors(user.name)) throw ApiException(HttpStatusCode.BadRequest, "bad_request", "Bad request")
            MfaTotp.update({ MfaTotp.username eq user.name }) { it[passkeyFirst] = method == "passkey" }
        }
    }

    suspend fun turnOff(
        user: User,
        sessionId: String,
    ) {
        requireRecentPassword(db, clock, sessionId)
        if (user.admin) throw mfaRequired()
        db.write { removeTwoStep(user.name) }
    }
}
