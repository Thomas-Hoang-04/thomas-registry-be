package hub.tokens

import hub.TOKEN_CERT
import hub.TOKEN_KEY
import hub.TestClock
import java.security.Signature
import java.security.cert.CertificateFactory
import java.time.Instant
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals

private const val CLAIMS =
    """{"iss":"thomas-hub","sub":"hub-bot","aud":"registry.example.com","exp":1798250700,"nbf":1798250400,"iat":1798250400,""" +
        """"access":[{"type":"repository","name":"team/app","actions":["delete"]}]}"""
private val JTI = Regex(""""jti":"[0-9a-f]{64}",""")

class TokenSignerTest {
    @Test
    fun `signs an ES256 token that its certificate verifies, with the certificate in x5c`() {
        val signer = TokenSigner(TOKEN_KEY, TOKEN_CERT, "registry.example.com", TestClock(Instant.parse("2026-12-26T02:00:00Z")))
        val token = signer.sign("hub-bot", listOf(Access("repository", "team/app", listOf("delete"))))
        val (header, claims, signature) = token.split(".")
        val cert = CertificateFactory.getInstance("X.509").generateCertificate(TOKEN_CERT.byteInputStream())
        val verifier = Signature.getInstance("SHA256withECDSAinP1363Format")
        verifier.initVerify(cert.publicKey)
        verifier.update("$header.$claims".toByteArray())
        assertEquals(true, verifier.verify(Base64.getUrlDecoder().decode(signature)))
        val x5c = Base64.getEncoder().encodeToString(cert.encoded)
        assertEquals("""{"alg":"ES256","typ":"JWT","x5c":["$x5c"]}""", decode(header))
        assertEquals(CLAIMS, decode(claims).replace(JTI, ""))
    }

    private fun decode(part: String) = String(Base64.getUrlDecoder().decode(part))
}
