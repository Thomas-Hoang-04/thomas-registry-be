package hub.catalog

import hub.db.Db
import hub.db.rows
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import java.sql.ResultSet

private const val RECENT_LIMIT = 10
private const val TOP_REPOS = 10

class OverviewService(
    private val db: Db,
    private val registryDataDir: Path,
    private val lastSyncAt: () -> String?,
    private val stale: () -> Boolean,
    private val gc: () -> GcStatus?,
) {
    suspend fun overview(): Overview {
        val (store, lastGc) =
            withContext(Dispatchers.IO) {
                Files.getFileStore(registryDataDir) to gc()
            }
        return db.read {
            val recent = rows(RECENT_PUSHES, RECENT_LIMIT, map = ::recentPush)
            val sizes = rows("$REPOS ORDER BY size_bytes DESC, name LIMIT ?", TOP_REPOS, map = ::repoSize)
            rows(OVERVIEW_COUNTS) { rs ->
                Overview(
                    repositories = rs.getInt("repositories"),
                    tags = rs.getInt("tags"),
                    images = rs.getInt("images"),
                    storedBytes = rs.getLong("stored_bytes"),
                    diskTotalBytes = store.totalSpace,
                    diskFreeBytes = store.usableSpace,
                    recentPushes = recent,
                    gc = lastGc,
                    needsAttention = emptyList(),
                    repoSizes = sizes,
                    lastSyncAt = lastSyncAt(),
                    stale = stale(),
                )
            }.single()
        }
    }
}

private fun recentPush(rs: ResultSet) =
    RecentPush(
        repo = rs.getString("repo"),
        tag = rs.getString("tag"),
        digest = rs.getString("digest"),
        pushedBy = rs.getString("pushed_by"),
        pushedAt = rs.getString("pushed_at"),
        alsoLatest = rs.getBoolean("also_latest"),
    )

private fun repoSize(rs: ResultSet) =
    RepoSize(
        name = rs.getString("name"),
        sizeBytes = rs.getLong("size_bytes"),
    )
