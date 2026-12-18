package hub.accounts

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import java.security.SecureRandom

private const val PASSWORD_LENGTH = 24
private const val BCRYPT_COST = 12
private val ALPHABET =
    buildList {
        addAll('a'..'z')
        addAll('A'..'Z')
        addAll('0'..'9')
    }
private val random = SecureRandom()
private val encoder = BCryptPasswordEncoder(BCryptPasswordEncoder.BCryptVersion.`$2Y`, BCRYPT_COST)

fun newPassword() = String(CharArray(PASSWORD_LENGTH) { ALPHABET[random.nextInt(ALPHABET.size)] })

fun bcrypt(password: String): String = encoder.encode(password)!!

fun passwordMatches(
    password: String,
    hash: String,
) = encoder.matches(password, hash)
