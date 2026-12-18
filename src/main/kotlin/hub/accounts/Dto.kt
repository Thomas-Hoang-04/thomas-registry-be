package hub.accounts

import hub.tokens.Scope
import kotlinx.serialization.Serializable

@Serializable
data class Account(
    val username: String,
    val role: String,
    val twoStep: String?,
    val description: String?,
    val scopes: List<Scope>?,
    val lastUsedAt: String?,
    val createdBy: String?,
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

@Serializable
data class NewSystemAccount(
    val username: String,
    val description: String? = null,
    val scopes: List<Scope>,
)

@Serializable
data class SystemAccountEdit(
    val description: String? = null,
    val scopes: List<Scope>,
)

@Serializable
data class SystemSecret(
    val username: String,
    val secret: String,
)

