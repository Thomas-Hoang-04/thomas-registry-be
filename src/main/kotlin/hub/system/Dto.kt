package hub.system

import kotlinx.serialization.Serializable

@Serializable
data class Health(
    val registry: String,
    val lastSyncAt: String?,
)
