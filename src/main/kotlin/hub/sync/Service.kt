package hub.sync

import hub.db.Db
import hub.db.ImagePlatforms
import hub.db.Images
import hub.db.ManifestBlobs
import hub.db.RepoImages
import hub.db.SyncState
import hub.db.Tags
import hub.registry.RegistryClient
import hub.registry.RegistryUnavailable
import hub.registry.commands
import hub.registry.isAttestation
import hub.registry.kind
import hub.registry.run
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.core.TextColumnType
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.notInList
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit

private const val ADD_REPO_IMAGE = "INSERT INTO repo_images (repo, digest) VALUES (?, ?) ON CONFLICT DO NOTHING"

class SyncService(
    private val db: Db,
    private val registry: RegistryClient,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(SyncService::class.java)

    fun lastSyncAt(): String? = SyncState.selectAll().single()[SyncState.lastSyncAt]

    fun stale(): Boolean = SyncState.selectAll().single()[SyncState.stale]

    suspend fun run() {
        try {
            fullSync()
        } catch (e: RegistryUnavailable) {
            db.write { SyncState.update { it[stale] = true } }
            log.warn("Full sync skipped: ${e.reason}")
        }
    }

    suspend fun repo(repo: String) {
        val tags = digests(repo)
        val added = index(repo, tags, known(), now())
        log.info("Synced $repo: ${tags.size} tags, $added new images")
    }

    private suspend fun fullSync() {
        val now = now()
        val repos = registry.repositories().associateWith { digests(it) }
        val known = known()
        val added = repos.entries.sumOf { (repo, tags) -> index(repo, tags, known, now) }
        db.write {
            Tags.deleteWhere { Tags.repo notInList repos.keys }
            RepoImages.deleteWhere { RepoImages.repo notInList repos.keys }
            SyncState.update {
                it[lastSyncAt] = now
                it[stale] = false
            }
        }
        log.info("Full sync finished: ${repos.size} repositories, ${repos.values.sumOf { it.size }} tags, $added new images")
    }

    private fun now() = clock.instant().truncatedTo(ChronoUnit.SECONDS).toString()

    private suspend fun known() = db.read { Images.select(Images.digest).map { it[Images.digest] } }.toMutableSet()

    private suspend fun digests(repo: String): Map<String, String> =
        registry.tags(repo).mapNotNull { tag -> registry.digestOf(repo, tag)?.let { tag to it } }.toMap()

    private suspend fun index(
        repo: String,
        tags: Map<String, String>,
        known: MutableSet<String>,
        now: String,
    ): Int {
        val added = tags.values.distinct().filter(known::add)
        for (digest in added) {
            val image = fetch(repo, digest)
            val platforms =
                image.manifest.manifests
                    .filter { known.add(it.digest) }
                    .map { fetch(repo, it.digest) }
            db.write { (platforms + image).forEach { store(it) } }
        }
        db.write { replaceTags(repo, tags, now) }
        return added.size
    }

    private suspend fun fetch(
        repo: String,
        digest: String,
    ): Fetched {
        val manifest = registry.manifest(repo, digest)
        val config = manifest.config?.takeIf { manifest.kind == "image" }?.let { registry.config(repo, it.digest) }
        return Fetched(digest, manifest, config)
    }

    private fun store(image: Fetched) {
        Images.insert {
            it[digest] = image.digest
            it[mediaType] = image.manifest.mediaType
            it[kind] = image.manifest.kind
            it[createdAt] = image.config?.created?.let { created -> Instant.parse(created).truncatedTo(ChronoUnit.SECONDS).toString() }
            it[os] = image.config?.os
            it[arch] = image.config?.architecture
            it[variant] = image.config?.variant
            it[config] = image.config?.let { found -> Json.encodeToString(found.config.run()) }
        }
        for (platform in image.manifest.manifests) {
            ImagePlatforms.insert {
                it[indexDigest] = image.digest
                it[platformDigest] = platform.digest
                it[os] = platform.platform?.os
                it[arch] = platform.platform?.architecture
                it[variant] = platform.platform?.variant
                it[isAttestation] = platform.isAttestation
            }
        }
        val layers = image.manifest.layers
        val commands = image.config?.commands(layers.size).orEmpty()
        val blobs = listOfNotNull(image.manifest.config) + layers
        blobs.forEachIndexed { i, blob ->
            ManifestBlobs.insert {
                it[manifestDigest] = image.digest
                it[position] = i
                it[blobDigest] = blob.digest
                it[role] = if (i == 0) "config" else "layer"
                it[mediaType] = blob.mediaType
                it[sizeBytes] = blob.size
                it[command] = commands.getOrNull(i - 1)
            }
        }
    }

    private fun JdbcTransaction.replaceTags(
        repo: String,
        tags: Map<String, String>,
        now: String,
    ) {
        val old = Tags.selectAll().where { Tags.repo eq repo }.associate { it[Tags.tag] to it[Tags.digest] }
        Tags.deleteWhere { (Tags.repo eq repo) and (tag notInList tags.keys) }
        for ((tag, digest) in tags) {
            when (old[tag]) {
                digest -> {}

                null -> {
                    Tags.insert {
                        it[Tags.repo] = repo
                        it[Tags.tag] = tag
                        it[Tags.digest] = digest
                        it[firstSeenAt] = now
                    }
                }

                else -> {
                    Tags.update({ (Tags.repo eq repo) and (Tags.tag eq tag) }) {
                        it[Tags.digest] = digest
                        it[firstSeenAt] = now
                        it[pushedAt] = null
                        it[pushedBy] = null
                    }
                }
            }
        }
        RepoImages.deleteWhere { (RepoImages.repo eq repo) and (digest notInList tags.values) }
        for (digest in tags.values.distinct()) {
            exec(ADD_REPO_IMAGE, listOf(TextColumnType() to repo, TextColumnType() to digest))
        }
    }
}
