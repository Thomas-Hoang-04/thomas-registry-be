package hub.auth

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.math.BigInteger
import java.net.URI
import java.nio.ByteBuffer
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.UUID

private const val ATTESTED = 0x5D
private const val ASSERTED = 0x1D
private const val COORDINATE_BYTES = 32

class SoftAuthenticator(
    private val origin: String,
    credentialId: String,
) {
    private val rawId = credentialId.toByteArray()
    private val keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private var counter = 0
    val id: String = b64(rawId)

    fun register(
        options: JsonObject,
        aaguid: UUID,
    ): String {
        val clientData = clientData("webauthn.create", options)
        val point = (keys.public as ECPublicKey).w
        val key =
            map(
                int(1) to int(2),
                int(3) to int(-7),
                int(-1) to int(1),
                int(-2) to bytes(coordinate(point.affineX)),
                int(-3) to bytes(coordinate(point.affineY)),
            )
        val authData = authData(ATTESTED) + uuid(aaguid) + byteArrayOf(0, rawId.size.toByte()) + rawId + key
        val attestation = map(text("fmt") to text("none"), text("attStmt") to map(), text("authData") to bytes(authData))
        return credential(
            buildJsonObject {
                put("clientDataJSON", b64(clientData))
                put("attestationObject", b64(attestation))
                putJsonArray("transports") { add("internal") }
            },
        )
    }

    fun signIn(
        options: JsonObject,
        username: String,
    ): String {
        val clientData = clientData("webauthn.get", options)
        counter++
        val authData = authData(ASSERTED)
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(keys.private)
        signer.update(authData + sha256(clientData))
        return credential(
            buildJsonObject {
                put("clientDataJSON", b64(clientData))
                put("authenticatorData", b64(authData))
                put("signature", b64(signer.sign()))
                put("userHandle", b64(username.toByteArray()))
            },
        )
    }

    private fun credential(response: JsonObject) =
        buildJsonObject {
            put("id", id)
            put("rawId", id)
            put("type", "public-key")
            put("response", response)
            put("clientExtensionResults", buildJsonObject {})
        }.toString()

    private fun clientData(
        type: String,
        options: JsonObject,
    ) = buildJsonObject {
        put("type", type)
        put("challenge", options.getValue("challenge").jsonPrimitive.content)
        put("origin", origin)
        put("crossOrigin", false)
    }.toString().toByteArray()

    private fun authData(flags: Int) =
        sha256(URI(origin).host.toByteArray()) + byteArrayOf(flags.toByte()) + ByteBuffer.allocate(4).putInt(counter).array()
}

private fun b64(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

private fun uuid(value: UUID) =
    ByteBuffer
        .allocate(16)
        .putLong(value.mostSignificantBits)
        .putLong(value.leastSignificantBits)
        .array()

private fun coordinate(value: BigInteger): ByteArray {
    val raw = value.toByteArray().takeLast(COORDINATE_BYTES).toByteArray()
    return ByteArray(COORDINATE_BYTES - raw.size) + raw
}

private fun head(
    major: Int,
    length: Int,
): ByteArray =
    when {
        length < 24 -> byteArrayOf((major shl 5 or length).toByte())
        length < 256 -> byteArrayOf((major shl 5 or 24).toByte(), length.toByte())
        else -> byteArrayOf((major shl 5 or 25).toByte(), (length shr 8).toByte(), length.toByte())
    }

private fun int(value: Int) = if (value >= 0) head(0, value) else head(1, -1 - value)

private fun bytes(value: ByteArray) = head(2, value.size) + value

private fun text(value: String) = value.toByteArray().let { head(3, it.size) + it }

private fun map(vararg entries: Pair<ByteArray, ByteArray>) = entries.fold(head(5, entries.size)) { all, (key, value) -> all + key + value }
