package hub.auth

import com.yubico.webauthn.CredentialRepository
import com.yubico.webauthn.RegisteredCredential
import com.yubico.webauthn.RelyingParty
import com.yubico.webauthn.data.AttestationConveyancePreference
import com.yubico.webauthn.data.PublicKeyCredentialDescriptor
import com.yubico.webauthn.data.RelyingPartyIdentity
import hub.db.Db
import hub.db.Passkeys
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.net.URI
import java.util.Optional
import com.yubico.webauthn.data.ByteArray as Bytes

private const val RP_NAME = "Thomas' Hub"

fun userHandle(username: String) = Bytes(username.toByteArray())

fun relyingParty(
    hubOrigin: String,
    credentials: CredentialRepository,
): RelyingParty =
    RelyingParty
        .builder()
        .identity(
            RelyingPartyIdentity
                .builder()
                .id(URI(hubOrigin).host)
                .name(RP_NAME)
                .build(),
        ).credentialRepository(credentials)
        .origins(setOf(hubOrigin))
        .attestationConveyancePreference(AttestationConveyancePreference.NONE)
        .build()

class PasskeyCredentials(
    private val db: Db,
) : CredentialRepository {
    override fun getCredentialIdsForUsername(username: String): Set<PublicKeyCredentialDescriptor> =
        read {
            Passkeys
                .selectAll()
                .where { Passkeys.username eq username }
                .map(::descriptor)
                .toSet()
        }

    override fun getUserHandleForUsername(username: String): Optional<Bytes> = Optional.of(userHandle(username))

    override fun getUsernameForUserHandle(userHandle: Bytes): Optional<String> = Optional.of(String(userHandle.bytes))

    override fun lookup(
        credentialId: Bytes,
        userHandle: Bytes,
    ): Optional<RegisteredCredential> = Optional.ofNullable(lookupAll(credentialId).firstOrNull { it.userHandle == userHandle })

    override fun lookupAll(credentialId: Bytes): Set<RegisteredCredential> =
        read {
            Passkeys
                .selectAll()
                .where { Passkeys.credentialId eq credentialId.base64Url }
                .map(::registered)
                .toSet()
        }

    private fun <T> read(block: JdbcTransaction.() -> T): T = runBlocking { db.read(block) }
}

private fun descriptor(row: ResultRow): PublicKeyCredentialDescriptor =
    PublicKeyCredentialDescriptor.builder().id(Bytes.fromBase64Url(row[Passkeys.credentialId])).build()

private fun registered(row: ResultRow): RegisteredCredential =
    RegisteredCredential
        .builder()
        .credentialId(Bytes.fromBase64Url(row[Passkeys.credentialId]))
        .userHandle(userHandle(row[Passkeys.username]))
        .publicKeyCose(Bytes(row[Passkeys.publicKey]))
        .signatureCount(row[Passkeys.signCount])
        .build()
