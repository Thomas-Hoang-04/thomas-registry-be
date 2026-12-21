package hub.auth

import com.yubico.webauthn.AssertionRequest
import com.yubico.webauthn.FinishAssertionOptions
import com.yubico.webauthn.FinishRegistrationOptions
import com.yubico.webauthn.RelyingParty
import com.yubico.webauthn.StartAssertionOptions
import com.yubico.webauthn.StartRegistrationOptions
import com.yubico.webauthn.data.AuthenticatorData
import com.yubico.webauthn.data.AuthenticatorSelectionCriteria
import com.yubico.webauthn.data.PublicKeyCredential
import com.yubico.webauthn.data.PublicKeyCredentialCreationOptions
import com.yubico.webauthn.data.ResidentKeyRequirement
import com.yubico.webauthn.data.UserIdentity
import com.yubico.webauthn.data.UserVerificationRequirement
import hub.accounts.Htpasswd
import hub.db.Db
import hub.db.Passkeys
import hub.db.Sessions
import hub.http.ApiException
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonObject
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.nio.ByteBuffer
import java.time.Clock
import java.time.Duration
import java.time.temporal.ChronoUnit
import java.util.Optional
import java.util.UUID
import com.yubico.webauthn.data.ByteArray as Bytes

private const val NICKNAME_MAX = 64
private const val BACKED_UP_FLAG = 0x10
private val SELECTION =
    AuthenticatorSelectionCriteria
        .builder()
        .residentKey(ResidentKeyRequirement.REQUIRED)
        .userVerification(UserVerificationRequirement.REQUIRED)
        .build()

class PasskeyService(
    private val db: Db,
    private val rp: RelyingParty,
    private val htpasswd: Htpasswd,
    private val auth: AuthService,
    private val clock: Clock,
) {
    private val registrations = Challenges<PublicKeyCredentialCreationOptions>(clock)
    private val assertions = Challenges<AssertionRequest>(clock)
    private val timeout = Duration.ofMinutes(CHALLENGE_MINUTES).toMillis()

    suspend fun registerOptions(
        user: User,
        sessionId: String,
    ): JsonElement {
        requireRecentPassword(db, clock, sessionId)
        val identity =
            UserIdentity
                .builder()
                .name(user.name)
                .displayName(user.name)
                .id(userHandle(user.name))
                .build()
        val options =
            StartRegistrationOptions
                .builder()
                .user(identity)
                .authenticatorSelection(SELECTION)
                .timeout(timeout)
                .build()
        val request = rp.startRegistration(options)
        registrations.put(request.challenge, request)
        return publicKey(request.toCredentialsCreateJson())
    }

    suspend fun register(
        user: User,
        json: String,
        userAgent: String,
    ): PasskeyAdded {
        val (credential, result) =
            runCatching {
                val credential = PublicKeyCredential.parseRegistrationResponseJson(json)
                val request = registrations.take(credential.response.clientData.challenge)!!.takeIf { it.user.name == user.name }!!
                credential to
                    rp.finishRegistration(
                        FinishRegistrationOptions
                            .builder()
                            .request(request)
                            .response(credential)
                            .build(),
                    )
            }.getOrElse { throw ApiException(HttpStatusCode.BadRequest, "passkey_failed", "This passkey couldn't be added") }
        val id = result.keyId.id.base64Url
        val aaguid = uuid(result.aaguid)
        val nickname = nickname(aaguid, userAgent)
        db.write {
            Passkeys.insert {
                it[credentialId] = id
                it[username] = user.name
                it[publicKey] = result.publicKeyCose.bytes
                it[signCount] = result.signatureCount
                it[transports] =
                    result.keyId.transports
                        .map { set -> set.joinToString(",") { t -> t.id } }
                        .orElse(null)
                it[Passkeys.aaguid] = aaguid
                it[backedUp] = backedUp(credential.response.parsedAuthenticatorData)
                it[Passkeys.nickname] = nickname
                it[createdAt] = now()
            }
        }
        return PasskeyAdded(id, nickname)
    }

    fun loginOptions(username: String? = null): JsonElement {
        val options =
            StartAssertionOptions
                .builder()
                .username(Optional.ofNullable(username))
                .userVerification(UserVerificationRequirement.REQUIRED)
                .timeout(timeout)
                .build()
        val request = rp.startAssertion(options)
        assertions.put(request.publicKeyCredentialRequestOptions.challenge, request)
        return publicKey(request.toCredentialsGetJson())
    }

    suspend fun signIn(json: String): String {
        val username =
            verify(json) ?: throw ApiException(HttpStatusCode.Unauthorized, "passkey_failed", "Couldn't sign in with this passkey")
        return auth.startSession(username, passwordEntered = false)
    }

    suspend fun confirm(
        user: User,
        sessionId: String,
        json: String,
    ) {
        if (verify(json) != user.name) {
            throw ApiException(HttpStatusCode.Forbidden, "passkey_failed", "Couldn't confirm with this passkey")
        }
        val session = sessionHash(sessionId)
        db.write { Sessions.update({ Sessions.idHash eq session }) { it[passwordAt] = now() } }
    }

    suspend fun verify(json: String): String? {
        val (credential, result) =
            runCatching {
                val credential = PublicKeyCredential.parseAssertionResponseJson(json)
                val request = assertions.take(credential.response.clientData.challenge)!!
                credential to
                    rp.finishAssertion(
                        FinishAssertionOptions
                            .builder()
                            .request(request)
                            .response(credential)
                            .build(),
                    )
            }.getOrNull()?.takeIf { (_, result) -> result.isSuccess && result.username in htpasswd.users() }
                ?: return null
        val id = result.credential.credentialId.base64Url
        db.write {
            Passkeys.update({ Passkeys.credentialId eq id }) {
                it[signCount] = result.signatureCount
                it[backedUp] = backedUp(credential.response.parsedAuthenticatorData)
                it[lastUsedAt] = now()
            }
        }
        return result.username
    }

    suspend fun list(user: User): List<Passkey> =
        db.read {
            Passkeys
                .selectAll()
                .where { Passkeys.username eq user.name }
                .orderBy(Passkeys.createdAt)
                .map {
                    Passkey(
                        it[Passkeys.credentialId],
                        it[Passkeys.nickname],
                        it[Passkeys.createdAt],
                        it[Passkeys.lastUsedAt],
                        it[Passkeys.backedUp],
                        provider(it[Passkeys.aaguid]),
                    )
                }
        }

    suspend fun rename(
        user: User,
        id: String,
        nickname: String,
    ) {
        if (nickname.length !in 1..NICKNAME_MAX) {
            throw ApiException(HttpStatusCode.BadRequest, "nickname_invalid", "Use 1–64 characters")
        }
        val changed =
            db.write {
                Passkeys.update({ (Passkeys.credentialId eq id) and (Passkeys.username eq user.name) }) { it[Passkeys.nickname] = nickname }
            }
        if (changed == 0) throw notFound()
    }

    suspend fun remove(
        user: User,
        id: String,
    ) {
        val removed =
            db.write {
                Passkeys.deleteWhere { (credentialId eq id) and (username eq user.name) }.also { factorRemoved(user) }
            }
        if (removed == 0) throw notFound()
    }

    fun prune() {
        registrations.prune()
        assertions.prune()
    }

    private fun publicKey(json: String) = Json.parseToJsonElement(json).jsonObject.getValue("publicKey")

    private fun uuid(bytes: Bytes): String {
        val buffer = ByteBuffer.wrap(bytes.bytes)
        return UUID(buffer.long, buffer.long).toString()
    }

    private fun backedUp(data: AuthenticatorData) = (data.flags.value.toInt() and BACKED_UP_FLAG) != 0

    private fun now() = clock.instant().truncatedTo(ChronoUnit.SECONDS).toString()

    private fun notFound() = ApiException(HttpStatusCode.NotFound, "not_found", "No such passkey")
}
