package hub.auth

import java.security.MessageDigest
import java.security.SecureRandom

private const val ID_BYTES = 32
private val random = SecureRandom()

fun newId(): String = ByteArray(ID_BYTES).also(random::nextBytes).toHexString()

fun sessionHash(id: String): String = MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).toHexString()
