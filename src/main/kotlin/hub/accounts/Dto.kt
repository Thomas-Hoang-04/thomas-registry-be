package hub.accounts

import kotlinx.serialization.Serializable

@Serializable
data class Account(
    val username: String,
    val role: String,
    val passkeyCount: Int,
    val imageCount: Int,
    val lastSignInAt: String?,
    val canReset: Boolean,
    val canRemove: Boolean,
)

@Serializable
data class NewAccount(
    val username: String,
)

@Serializable
data class ResetRequest(
    val removePasskeys: Boolean = true,
    val removeTokens: Boolean = true,
)

@Serializable
data class MfaReset(
    val removePasskeys: Boolean = true,
)

@Serializable
data class AccountPassword(
    val username: String,
    val password: String,
)
