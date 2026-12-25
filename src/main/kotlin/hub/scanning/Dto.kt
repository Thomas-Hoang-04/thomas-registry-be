package hub.scanning

import kotlinx.serialization.Serializable

@Serializable
data class CheckPlatform(
    val os: String,
    val arch: String,
    val variant: String?,
)

@Serializable
data class Counts(
    val critical: Int,
    val high: Int,
    val medium: Int,
    val low: Int,
)

@Serializable
data class Coverage(
    val checked: Int,
    val total: Int,
)

@Serializable
data class QueuedCheck(
    val ref: String,
    val digest: String,
    val platform: CheckPlatform,
    val reason: String,
    val requestedBy: String?,
    val status: String,
)

@Serializable
data class RecentCheck(
    val ref: String,
    val digest: String,
    val platform: CheckPlatform,
    val counts: Counts?,
    val tookMs: Long,
    val finishedAt: String,
    val error: String?,
)

@Serializable
data class ScannerStatus(
    val scanner: String,
    val dbUpdatedAt: String?,
    val images: Coverage,
    val queue: List<QueuedCheck>,
    val recent: List<RecentCheck>,
)

@Serializable
data class Issue(
    val id: String,
    val severity: String,
    val pkg: String,
    val installed: String,
    val fixed: String?,
    val title: String?,
    val url: String?,
    val paths: List<String>,
    val description: String?,
    val cvssScore: Double?,
    val cvssVector: String?,
    val publishedAt: String?,
    val fixStatus: String?,
)

@Serializable
data class Scan(
    val status: String,
    val scannedAt: String?,
    val dbUpdatedAt: String?,
    val counts: Counts?,
    val error: String?,
    val findings: List<Issue>,
)
