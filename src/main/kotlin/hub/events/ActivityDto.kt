package hub.events

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
sealed interface Client

@Serializable
@SerialName("tool")
data class ToolClient(
    val label: String,
) : Client

@Serializable
@SerialName("hub")
data object HubClient : Client

@Serializable
@SerialName("rule")
data class RuleClient(
    val rule: String,
) : Client

@Serializable
data class ActivityRow(
    val id: Long,
    val at: String,
    val action: String,
    val repo: String,
    val tag: String?,
    val digest: String?,
    val actor: String?,
    val client: Client?,
    val tagExists: Boolean,
    val unexpected: String?,
)

@Serializable
data class ActivityPage(
    val items: List<ActivityRow>,
    val next: String?,
)
