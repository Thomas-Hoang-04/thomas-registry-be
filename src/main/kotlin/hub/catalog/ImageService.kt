package hub.catalog

import hub.auth.User
import hub.db.Db
import hub.db.rows
import hub.registry.RunConfig
import kotlinx.serialization.json.Json
import java.sql.ResultSet

private const val DIGEST_PREFIX = "sha256:"

class ImageService(
    private val db: Db,
    private val stale: () -> Boolean,
) {
    suspend fun image(
        repo: String,
        ref: String,
        user: User,
    ): ImageDetail =
        db.read {
            val digest =
                if (ref.startsWith(DIGEST_PREFIX)) {
                    ref
                } else {
                    rows(IMAGE_DIGEST, repo, ref) { it.getString(1) }.singleOrNull() ?: notFound()
                }
            val tags = rows(IMAGE_TAGS, repo, digest) { it.getString(1) }
            if (tags.isEmpty()) notFound()
            val layers =
                rows(IMAGE_LAYERS, digest, digest) {
                    it.getString("manifest_digest") to layer(it)
                }.groupBy({ it.first }, { it.second })
            val platforms = rows(IMAGE_PLATFORMS, digest, digest) { imagePlatform(it, layers) }
            rows(IMAGE, repo, repo, repo, user.name, repo, digest) { rs ->
                val pushedBy = rs.getString("pushed_by")
                ImageDetail(
                    digest = rs.getString("digest"),
                    mediaType = rs.getString("media_type"),
                    tags = tags,
                    attestations = rs.getInt("attestations"),
                    pushedAt = rs.getString("pushed_at"),
                    approximate = rs.getBoolean("approximate"),
                    pushedBy = pushedBy,
                    pullCount = rs.getInt("pull_count"),
                    canDeleteImage = canDeleteImage(user, pushedBy, rs.getInt("others")),
                    platforms = platforms,
                    stale = stale(),
                )
            }.single()
        }
}

private fun imagePlatform(
    rs: ResultSet,
    layers: Map<String, List<Layer>>,
): ImagePlatform {
    val digest = rs.getString("digest")
    val run = Json.decodeFromString<RunConfig>(rs.getString("config"))
    return ImagePlatform(
        os = rs.getString("os"),
        arch = rs.getString("arch"),
        variant = rs.getString("variant"),
        digest = digest,
        sizeBytes = rs.getLong("size_bytes"),
        config =
            PlatformConfig(
                created = rs.getString("created_at"),
                entrypoint = run.entrypoint,
                cmd = run.cmd,
                user = run.user,
                workingDir = run.workingDir,
                ports = run.ports,
                env = run.env,
                labels = run.labels,
            ),
        layers = layers[digest].orEmpty(),
    )
}

private fun layer(rs: ResultSet) =
    Layer(
        digest = rs.getString("blob_digest"),
        sizeBytes = rs.getLong("size_bytes"),
        compression = compression(rs.getString("media_type")),
        command = rs.getString("command"),
    )

private fun compression(mediaType: String): String? =
    when {
        mediaType.endsWith("+zstd") || mediaType.endsWith(".zstd") -> "zstd"
        mediaType.endsWith("+gzip") || mediaType.endsWith(".gzip") -> "gzip"
        else -> null
    }
