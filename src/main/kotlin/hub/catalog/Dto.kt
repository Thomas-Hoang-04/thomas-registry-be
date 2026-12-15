package hub.catalog

import kotlinx.serialization.Serializable

@Serializable
data class Repo(
    val name: String,
    val tagCount: Int,
    val sizeBytes: Long,
    val pullCount: Int,
    val lastPushedAt: String?,
    val lastPushedBy: String?,
)

@Serializable
data class RepoPage(
    val items: List<Repo>,
    val total: Int,
    val stale: Boolean,
)

@Serializable
data class Platform(
    val os: String,
    val arch: String,
    val variant: String?,
    val digest: String,
    val sizeBytes: Long,
    val vulns: Vulns,
    val canCheck: Boolean,
)

@Serializable
data class Vulns(
    val status: String,
    val critical: Int,
    val high: Int,
)

@Serializable
data class TagRow(
    val tag: String,
    val digest: String,
    val kind: String,
    val platforms: List<Platform>,
    val sizeBytes: Long,
    val pullCount: Int,
    val createdAt: String?,
    val pushedAt: String,
    val pushedBy: String?,
    val approximate: Boolean,
    val vulns: Vulns?,
    val canRemoveTag: Boolean,
    val canDeleteImage: Boolean,
    val canCheck: Boolean,
)

@Serializable
data class RepoDetail(
    val name: String,
    val tagCount: Int,
    val sizeBytes: Long,
    val pullCount: Int,
    val lastPushedAt: String?,
    val lastPushedBy: String?,
    val tags: List<TagRow>,
    val stale: Boolean,
)
