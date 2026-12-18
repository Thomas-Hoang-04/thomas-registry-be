package hub.auth

import hub.db.MfaRecoveryCodes
import hub.db.MfaTotp
import hub.db.Passkeys
import hub.http.ApiException
import io.ktor.http.HttpStatusCode
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.selectAll

fun twoStepOn(user: String) = hasFactor(user) && hasCodes(user)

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

fun mfaRequired() = ApiException(HttpStatusCode.Forbidden, "mfa_required", "Admins need two-step sign-in")

private fun hasFactor(user: String) =
    MfaTotp.selectAll().where { MfaTotp.username eq user }.any() || Passkeys.selectAll().where { Passkeys.username eq user }.any()

private fun hasCodes(user: String) = MfaRecoveryCodes.selectAll().where { MfaRecoveryCodes.username eq user }.any()
