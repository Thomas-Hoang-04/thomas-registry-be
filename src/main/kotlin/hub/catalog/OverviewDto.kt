package hub.catalog

import kotlinx.serialization.Serializable

@Serializable
data class RecentPush(
    val repo: String,
    val tag: String,
    val digest: String,
    val pushedBy: String,
    val pushedAt: String,
    val alsoLatest: Boolean,
)

@Serializable
data class GcStatus(
    val finishedAt: String,
    val dryRun: Boolean,
    val result: String,
    val removedFiles: Int?,
    val nextRun: String?,
)

@Serializable
data class Attention(
    val repo: String,
    val tag: String,
    val digest: String,
    val critical: Int,
    val high: Int,
)

@Serializable
data class RepoSize(
    val name: String,
    val sizeBytes: Long,
)

@Serializable
data class Overview(
    val repositories: Int,
    val tags: Int,
    val images: Int,
    val storedBytes: Long,
    val diskTotalBytes: Long,
    val diskFreeBytes: Long,
    val recentPushes: List<RecentPush>,
    val gc: GcStatus?,
    val needsAttention: List<Attention>,
    val repoSizes: List<RepoSize>,
    val lastSyncAt: String?,
    val stale: Boolean,
)
