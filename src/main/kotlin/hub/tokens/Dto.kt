package hub.tokens

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class Access(
    val type: String,
    val name: String,
    val actions: List<String>,
)

@Serializable
data class Scope(
    val pattern: String,
    val access: String,
)

@Serializable
data class RegistryToken(
    val token: String,
    @SerialName("access_token") val accessToken: String,
    @SerialName("expires_in") val expiresIn: Long,
    @SerialName("issued_at") val issuedAt: String,
)
