package hub.auth

import java.security.MessageDigest

fun sessionHash(id: String): String = MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).toHexString()
