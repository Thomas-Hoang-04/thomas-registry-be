package hub.auth

import hub.db.Activity
import hub.db.Db
import hub.db.MfaRecoveryCodes
import hub.db.MfaTotp
import hub.http.ApiException
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.JsonElement
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Clock
import java.time.temporal.ChronoUnit

class SecondStep(
    private val db: Db,
    private val sealer: Sealer,
    private val auth: AuthService,
    private val passkeys: PasskeyService,
    private val clock: Clock,
) {
    suspend fun totp(
        user: User,
        pendingId: String,
        code: String,
    ): String {
        val right =
            db.write {
                val app = MfaTotp.selectAll().where { MfaTotp.username eq user.name }.singleOrNull()
                val step = app?.let { totpStep(sealer.open(it[MfaTotp.secretEnc]), code, clock.instant(), it[MfaTotp.lastStep]) }
                if (step != null) MfaTotp.update({ MfaTotp.username eq user.name }) { it[lastStep] = step }
                step != null
            }
        return finish(user, pendingId, right)
    }

    suspend fun recovery(
        user: User,
        pendingId: String,
        code: String,
    ): String {
        val hash = recoveryHash(code)
        val now = clock.instant().truncatedTo(ChronoUnit.SECONDS).toString()
        val right =
            db.write {
                val mine = (MfaRecoveryCodes.username eq user.name) and (MfaRecoveryCodes.codeHash eq hash)
                val used = MfaRecoveryCodes.update({ mine and MfaRecoveryCodes.usedAt.isNull() }) { it[usedAt] = now }
                if (used == 1) {
                    Activity.insert {
                        it[at] = now
                        it[origin] = "hub"
                        it[action] = "mfa_recovery_used"
                        it[actor] = user.name
                    }
                }
                used == 1
            }
        return finish(user, pendingId, right)
    }

    fun passkeyOptions(user: User): JsonElement = passkeys.loginOptions(user.name)

    suspend fun passkey(
        user: User,
        pendingId: String,
        json: String,
    ): String = finish(user, pendingId, passkeys.verify(json) == user.name)

    private suspend fun finish(
        user: User,
        pendingId: String,
        right: Boolean,
    ): String {
        if (!right) {
            auth.pending.wrongCode(pendingId)
            throw ApiException(HttpStatusCode.Unauthorized, "mfa_failed", "That code didn't work")
        }
        auth.pending.end(pendingId)
        return auth.startSession(user.name, passwordEntered = true)
    }
}
