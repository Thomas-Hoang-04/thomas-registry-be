package hub.catalog

import kotlinx.serialization.Serializable

@Serializable
data class Layer(
    val digest: String,
    val sizeBytes: Long,
    val compression: String?,
    val command: String?,
)

@Serializable
data class PlatformConfig(
    val created: String?,
    val entrypoint: List<String>?,
    val cmd: List<String>?,
    val user: String?,
    val workingDir: String?,
    val ports: List<String>,
    val env: List<String>,
    val labels: Map<String, String>,
)

@Serializable
data class ImagePlatform(
    val os: String,
    val arch: String,
    val variant: String?,
    val digest: String,
    val sizeBytes: Long,
    val config: PlatformConfig,
    val layers: List<Layer>,
)

@Serializable
data class ImageDetail(
    val digest: String,
    val mediaType: String,
    val tags: List<String>,
    val attestations: Int,
    val pushedAt: String,
    val approximate: Boolean,
    val pushedBy: String?,
    val pullCount: Int,
    val canDeleteImage: Boolean,
    val platforms: List<ImagePlatform>,
    val stale: Boolean,
)
