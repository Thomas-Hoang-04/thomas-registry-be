package hub.registry

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class Catalog(
    val repositories: List<String>,
)

@Serializable
data class TagList(
    val tags: List<String>? = null,
)

@Serializable
data class Platform(
    val os: String,
    val architecture: String,
    val variant: String? = null,
)

@Serializable
data class Descriptor(
    val mediaType: String,
    val digest: String,
    val size: Long,
    val platform: Platform? = null,
    val annotations: Map<String, String> = emptyMap(),
)

@Serializable
data class Manifest(
    val mediaType: String = "",
    val manifests: List<Descriptor> = emptyList(),
    val config: Descriptor? = null,
    val layers: List<Descriptor> = emptyList(),
) {
    val isIndex get() = mediaType == MediaTypes.OCI_INDEX || mediaType == MediaTypes.DOCKER_LIST
}

@Serializable
data class History(
    @SerialName("created_by") val createdBy: String? = null,
    @SerialName("empty_layer") val emptyLayer: Boolean = false,
)

@Serializable
data class ContainerConfig(
    @SerialName("Entrypoint") val entrypoint: List<String>? = null,
    @SerialName("Cmd") val cmd: List<String>? = null,
    @SerialName("User") val user: String = "",
    @SerialName("WorkingDir") val workingDir: String = "",
    @SerialName("ExposedPorts") val exposedPorts: Map<String, JsonObject> = emptyMap(),
    @SerialName("Env") val env: List<String> = emptyList(),
    @SerialName("Labels") val labels: Map<String, String> = emptyMap(),
)

@Serializable
data class ImageConfig(
    val os: String? = null,
    val architecture: String? = null,
    val variant: String? = null,
    val created: String? = null,
    val history: List<History> = emptyList(),
    val config: ContainerConfig = ContainerConfig(),
)

@Serializable
data class RunConfig(
    val entrypoint: List<String>?,
    val cmd: List<String>?,
    val user: String?,
    val workingDir: String?,
    val ports: List<String>,
    val env: List<String>,
    val labels: Map<String, String>,
)
