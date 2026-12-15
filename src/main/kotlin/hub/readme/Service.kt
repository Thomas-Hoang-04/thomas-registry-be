package hub.readme

import hub.auth.User
import hub.catalog.notFound
import hub.db.Activity
import hub.db.Db
import hub.db.ReadmeImages
import hub.db.Readmes
import hub.db.Tags
import hub.http.ApiException
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readBuffer
import kotlinx.io.readByteArray
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.sum
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.upsert
import java.security.SecureRandom
import java.time.Clock
import java.time.temporal.ChronoUnit

private const val README_MAX_BYTES = 1_000_000
private const val README_BODY_MAX_BYTES = 2_000_000L
private const val IMAGE_MAX_BYTES = 2_000_000
private const val REPO_IMAGES_MAX_BYTES = 20_000_000
private const val UNUSED_IMAGE_HOURS = 24L
private const val ID_BYTES = 16
private const val IMAGE_URL = "/api/readme-images/"
private val MAGIC =
    mapOf(
        "image/png" to listOf(0 to "89504e47"),
        "image/jpeg" to listOf(0 to "ffd8ff"),
        "image/gif" to listOf(0 to "47494638"),
        "image/webp" to listOf(0 to "52494646", 8 to "57454250"),
    )

class ReadmeService(
    private val db: Db,
    private val clock: Clock,
) {
    private val random = SecureRandom()

    suspend fun readme(
        user: User,
        repo: String,
    ): Readme =
        db.read {
            val canEdit = canEdit(user, repo)
            val row = Readmes.selectAll().where { Readmes.repo eq repo }.singleOrNull()
            Readme(row?.get(Readmes.markdown), row?.get(Readmes.updatedBy), row?.get(Readmes.updatedAt), canEdit)
        }

    suspend fun save(
        user: User,
        repo: String,
        body: ByteReadChannel,
    ) {
        db.read { mayEdit(user, repo) }
        val bytes = body.readBuffer(README_BODY_MAX_BYTES + 1).readByteArray()
        if (bytes.size > README_BODY_MAX_BYTES) throw tooLarge()
        val markdown = Json.decodeFromString<ReadmeBody>(bytes.decodeToString()).markdown
        if (markdown.encodeToByteArray().size > README_MAX_BYTES) throw tooLarge()
        val now = now()
        val cutoff =
            clock
                .instant()
                .minus(UNUSED_IMAGE_HOURS, ChronoUnit.HOURS)
                .truncatedTo(ChronoUnit.SECONDS)
                .toString()
        db.write {
            Readmes.upsert(Readmes.repo) {
                it[Readmes.repo] = repo
                it[Readmes.markdown] = markdown
                it[updatedBy] = user.name
                it[updatedAt] = now
            }
            val unused =
                ReadmeImages
                    .select(ReadmeImages.id)
                    .where { (ReadmeImages.repo eq repo) and (ReadmeImages.uploadedAt less cutoff) }
                    .map { it[ReadmeImages.id] }
                    .filterNot { it in markdown }
            ReadmeImages.deleteWhere { id inList unused }
            record(user, repo, now)
        }
    }

    suspend fun delete(
        user: User,
        repo: String,
    ) {
        db.write {
            mayEdit(user, repo)
            Readmes.deleteWhere { Readmes.repo eq repo }
            ReadmeImages.deleteWhere { ReadmeImages.repo eq repo }
            record(user, repo, now())
        }
    }

    suspend fun addImage(
        user: User,
        repo: String,
        body: ByteReadChannel,
    ): ReadmeImage {
        db.read { mayEdit(user, repo) }
        val bytes = body.readBuffer(IMAGE_MAX_BYTES + 1L).readByteArray()
        if (bytes.size > IMAGE_MAX_BYTES) {
            throw ApiException(HttpStatusCode.BadRequest, "image_too_large", "An image can be up to 2,000,000 bytes")
        }
        val type = mediaType(bytes) ?: throw ApiException(HttpStatusCode.BadRequest, "image_type", "Use a PNG, JPEG, GIF or WebP image")
        val id = ByteArray(ID_BYTES).also(random::nextBytes).toHexString()
        db.write {
            val total = ReadmeImages.sizeBytes.sum()
            val used = ReadmeImages.select(total).where { ReadmeImages.repo eq repo }.single()[total] ?: 0
            if (used + bytes.size > REPO_IMAGES_MAX_BYTES) {
                throw ApiException(HttpStatusCode.Conflict, "image_quota", "This repository's README images are full")
            }
            ReadmeImages.insert {
                it[ReadmeImages.id] = id
                it[ReadmeImages.repo] = repo
                it[mediaType] = type
                it[ReadmeImages.bytes] = bytes
                it[sizeBytes] = bytes.size
                it[uploadedBy] = user.name
                it[uploadedAt] = now()
            }
        }
        return ReadmeImage(id, IMAGE_URL + id, bytes.size)
    }

    suspend fun image(id: String): StoredImage =
        db.read {
            ReadmeImages
                .selectAll()
                .where { ReadmeImages.id eq id }
                .singleOrNull()
                ?.let { StoredImage(it[ReadmeImages.mediaType], it[ReadmeImages.bytes]) }
        } ?: notFound()

    private fun canEdit(
        user: User,
        repo: String,
    ): Boolean {
        val pushers = Tags.select(Tags.pushedBy).where { Tags.repo eq repo }.map { it[Tags.pushedBy] }
        if (pushers.isEmpty()) notFound()
        return user.admin || user.name in pushers
    }

    private fun mayEdit(
        user: User,
        repo: String,
    ) {
        if (!canEdit(user, repo)) {
            throw ApiException(HttpStatusCode.Forbidden, "not_owner", "Only an admin or someone who pushed here can change this")
        }
    }

    private fun record(
        user: User,
        repo: String,
        at: String,
    ) {
        Activity.insert {
            it[Activity.at] = at
            it[origin] = "hub"
            it[action] = "edit_readme"
            it[Activity.repo] = repo
            it[actor] = user.name
        }
    }

    private fun now() = clock.instant().truncatedTo(ChronoUnit.SECONDS).toString()

    private fun tooLarge() = ApiException(HttpStatusCode.BadRequest, "readme_too_large", "A README can be up to 1,000,000 bytes")
}

private fun mediaType(bytes: ByteArray) =
    MAGIC.entries.firstOrNull { (_, parts) -> parts.all { (at, hex) -> bytes.has(at, hex.hexToByteArray()) } }?.key

private fun ByteArray.has(
    at: Int,
    magic: ByteArray,
) = size >= at + magic.size && copyOfRange(at, at + magic.size).contentEquals(magic)
