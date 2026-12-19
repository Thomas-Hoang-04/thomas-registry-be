package hub.auth

import hub.db.MfaRecoveryCodes
import hub.db.MfaTotp
import hub.db.Passkeys
import hub.http.ApiException
import io.ktor.http.HttpStatusCode
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.selectAll

fun twoStepOn(user: String) = hasFactor(user) && hasCodes(user)

fun secondSteps(user: String): List<String> =
    if (twoStepOn(user)) {
        factors(user) + listOfNotNull("recovery".takeIf { hasUnusedCodes(user) })
    } else {
        emptyList()
    }

fun factors(user: String): List<String> {
    val appFirst = listOfNotNull("totp".takeIf { hasApp(user) }, "passkey".takeIf { hasPasskey(user) })
    return if (passkeyFirst(user)) appFirst.reversed() else appFirst
}

fun removeTwoStep(user: String) {
    MfaTotp.deleteWhere { username eq user }
    MfaRecoveryCodes.deleteWhere { username eq user }
}

fun dropSpareCodes(user: String) {
    if (!hasFactor(user)) MfaRecoveryCodes.deleteWhere { username eq user }
}

fun factorRemoved(user: User) {
    if (user.admin && hasCodes(user.name) && !hasFactor(user.name)) throw mfaRequired()
    dropSpareCodes(user.name)
}

fun mfaRequired() = ApiException(HttpStatusCode.Forbidden, "mfa_required", "Admins need multi-factor authentication")

private fun hasFactor(user: String) = hasApp(user) || hasPasskey(user)

private fun hasApp(user: String) = MfaTotp.selectAll().where { MfaTotp.username eq user }.any()

private fun passkeyFirst(user: String) = MfaTotp.selectAll().where { (MfaTotp.username eq user) and (MfaTotp.passkeyFirst eq true) }.any()

private fun hasPasskey(user: String) = Passkeys.selectAll().where { Passkeys.username eq user }.any()

private fun hasUnusedCodes(user: String) =
    MfaRecoveryCodes.selectAll().where { (MfaRecoveryCodes.username eq user) and MfaRecoveryCodes.usedAt.isNull() }.any()

private fun hasCodes(user: String) = MfaRecoveryCodes.selectAll().where { MfaRecoveryCodes.username eq user }.any()
