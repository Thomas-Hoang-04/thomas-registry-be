package hub.auth

import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.time.Instant
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

private const val SECRET_BYTES = 20
private const val STEP_SECONDS = 30L
private const val DRIFT_STEPS = 1L
private const val DIGITS = 6
private const val CODES = 1_000_000
private const val HMAC = "HmacSHA1"
private const val BASE32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
private const val BASE32_LENGTH = 32
private const val ISSUER = "Thomas'%20Hub"
private val random = SecureRandom()

fun newTotpSecret() = ByteArray(SECRET_BYTES).also(random::nextBytes)

fun base32(secret: ByteArray) =
    BigInteger(1, secret)
        .toString(BASE32.length)
        .padStart(BASE32_LENGTH, '0')
        .map { BASE32[it.digitToInt(BASE32.length)] }
        .joinToString("")

fun totpUri(
    username: String,
    secret: ByteArray,
) = "otpauth://totp/$ISSUER:$username?secret=${base32(secret)}&issuer=$ISSUER"

fun totpCode(
    secret: ByteArray,
    step: Long,
): String {
    val mac = Mac.getInstance(HMAC).apply { init(SecretKeySpec(secret, HMAC)) }
    val hash = mac.doFinal(ByteBuffer.allocate(Long.SIZE_BYTES).putLong(step).array())
    val offset = hash.last().toInt() and 0xf
    val number = ByteBuffer.wrap(hash).getInt(offset) and Int.MAX_VALUE
    return (number % CODES).toString().padStart(DIGITS, '0')
}

fun totpStep(
    secret: ByteArray,
    code: String,
    now: Instant,
    lastStep: Long = 0,
): Long? {
    val step = now.epochSecond / STEP_SECONDS
    return (step - DRIFT_STEPS..step + DRIFT_STEPS).firstOrNull { it > lastStep && totpCode(secret, it) == code }
}
