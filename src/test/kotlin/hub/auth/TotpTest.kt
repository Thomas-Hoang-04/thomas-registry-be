package hub.auth

import java.time.Instant
import javax.crypto.AEADBadTagException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

private val SECRET = "12345678901234567890".toByteArray()
private val RFC_6238 =
    mapOf(
        59L to "287082",
        1111111109L to "081804",
        1111111111L to "050471",
        1234567890L to "005924",
        2000000000L to "279037",
        20000000000L to "353130",
    )

class TotpTest {
    @Test
    fun `gives RFC 6238's codes`() = assertEquals(RFC_6238, RFC_6238.mapValues { (time, _) -> totpCode(SECRET, time / 30) })

    @Test
    fun `accepts one step of drift either way, and each step once`() {
        val now = Instant.ofEpochSecond(1111111111)
        val step = 1111111111L / 30
        val steps = (step - 2..step + 2).map { totpStep(SECRET, totpCode(SECRET, it), now) }
        assertEquals(listOf(null, step - 1, step, step + 1, null), steps)
        assertEquals(null, totpStep(SECRET, totpCode(SECRET, step), now, lastStep = step))
        assertEquals(step + 1, totpStep(SECRET, totpCode(SECRET, step + 1), now, lastStep = step))
    }

    @Test
    fun `writes the secret as an authenticator app reads it`() {
        val text = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
        assertEquals("otpauth://totp/Thomas'%20Hub:minh?secret=$text&issuer=Thomas'%20Hub", totpUri("minh", SECRET))
        assertEquals("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAB", base32(ByteArray(20).also { it[19] = 1 }))
    }

    @Test
    fun `a sealed secret opens only with its own key`() {
        val sealer = Sealer(ByteArray(32))
        val sealed = sealer.seal(SECRET)
        assertContentEquals(SECRET, sealer.open(sealed))
        assertEquals(false, sealed.contentEquals(sealer.seal(SECRET)))
        assertFailsWith<AEADBadTagException> { Sealer(ByteArray(32) { 1 }).open(sealed) }
    }
}
