package hub.auth

import hub.db.MfaRecoveryCodes
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import java.security.SecureRandom

private const val CODE_COUNT = 10
private const val HALF = 5
private const val CROCKFORD = "0123456789abcdefghjkmnpqrstvwxyz"
private val random = SecureRandom()

fun replaceCodes(user: String): List<String> {
    val codes = List(CODE_COUNT) { "${half()}-${half()}" }
    MfaRecoveryCodes.deleteWhere { username eq user }
    MfaRecoveryCodes.batchInsert(codes) {
        this[MfaRecoveryCodes.username] = user
        this[MfaRecoveryCodes.codeHash] = sessionHash(it)
    }
    return codes
}

fun recoveryHash(typed: String) =
    sessionHash(
        typed
            .lowercase()
            .filter(Char::isLetterOrDigit)
            .chunked(HALF)
            .joinToString("-"),
    )

private fun half() = String(CharArray(HALF) { CROCKFORD[random.nextInt(CROCKFORD.length)] })
