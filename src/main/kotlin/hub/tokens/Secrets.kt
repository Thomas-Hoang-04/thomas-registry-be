package hub.tokens

import java.security.SecureRandom

const val TOKEN_PREFIX = "thub_"
const val SYSTEM_PREFIX = "thub_sys_"
private const val SECRET_LENGTH = 40
private const val BASE62 = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
private val random = SecureRandom()

fun newSecret(prefix: String) = prefix + String(CharArray(SECRET_LENGTH) { BASE62[random.nextInt(BASE62.length)] })
