package hub.registry

import kotlinx.serialization.Serializable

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
