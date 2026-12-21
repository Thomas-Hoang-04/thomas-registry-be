package hub.auth

import kotlinx.serialization.Serializable

@Serializable
data class LoginRequest(
    val username: String,
    val password: String,
)

@Serializable
data class Me(
    val username: String,
    val admin: Boolean,
    val passkeyCount: Int,
    val registryHost: String,
    val mfaSetupRequired: Boolean,
    val twoStep: Boolean,
    val systemAccounts: List<String>,
)

@Serializable
data class SessionCookie(
    val id: String,
)

@Serializable
data class MfaCookie(
    val id: String,
)

@Serializable
data class LoginNext(
    val next: String,
    val methods: List<String>,
)

data class User(
    val name: String,
    val admin: Boolean,
    val mfaSetup: Boolean = false,
)

@Serializable
data class PasswordConfirm(
    val password: String,
)

@Serializable
data class PasswordChange(
    val currentPassword: String,
    val newPassword: String,
)

@Serializable
data class PasskeyAdded(
    val id: String,
    val nickname: String,
)

@Serializable
data class Passkey(
    val id: String,
    val nickname: String,
    val createdAt: String,
    val lastUsedAt: String?,
    val backedUp: Boolean,
    val provider: String?,
)

@Serializable
data class PasskeyName(
    val nickname: String,
)

@Serializable
data class Mfa(
    val enabled: Boolean,
    val required: Boolean,
    val totpSince: String?,
    val passkeyCount: Int,
    val recoveryCodesLeft: Int,
    val defaultMethod: String?,
)

@Serializable
data class DefaultMethod(
    val method: String,
)

@Serializable
data class TotpSetup(
    val secret: String,
    val uri: String,
)

@Serializable
data class MfaCode(
    val code: String,
)

@Serializable
data class NewCodes(
    val recoveryCodes: List<String>?,
)
