package hub.tokens

import hub.auth.newId
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Clock
import java.util.Base64

const val TOKEN_SECONDS = 300L
private const val ISSUER = "thomas-hub"
private val PEM_LINES = Regex("-----[A-Z ]+-----")
private val base64Url = Base64.getUrlEncoder().withoutPadding()

@Serializable
private data class Header(
    val alg: String,
    val typ: String,
    val x5c: List<String>,
)

@Serializable
private data class Claims(
    val iss: String,
    val sub: String,
    val aud: String,
    val exp: Long,
    val nbf: Long,
    val iat: Long,
    val jti: String,
    val access: List<Access>,
)

class TokenSigner(
    keyPem: String,
    certPem: String,
    private val service: String,
    private val clock: Clock,
) {
    private val key = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(der(keyPem)))
    private val certificate = Base64.getEncoder().encodeToString(der(certPem))
    private val header = encode(Json.encodeToString(Header("ES256", "JWT", listOf(certificate))))

    fun sign(
        subject: String,
        access: List<Access>,
        seconds: Long = TOKEN_SECONDS,
    ): String {
        val now = clock.instant().epochSecond
        val claims = Claims(ISSUER, subject, service, now + seconds, now, now, newId(), access)
        val body = "$header.${encode(Json.encodeToString(claims))}"
        val signature = Signature.getInstance("SHA256withECDSAinP1363Format")
        signature.initSign(key)
        signature.update(body.toByteArray())
        return "$body.${base64Url.encodeToString(signature.sign())}"
    }
}

private fun der(pem: String): ByteArray = Base64.getMimeDecoder().decode(pem.replace(PEM_LINES, ""))

private fun encode(json: String): String = base64Url.encodeToString(json.toByteArray())
