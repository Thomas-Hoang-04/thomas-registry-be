package hub.events

import hub.db.Db
import hub.db.ImagePlatforms
import hub.db.RepoImages
import hub.db.Tags
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Instant

private const val JOIN_SECONDS = 30L

private data class OpenPull(
    val repo: String,
    val addr: String,
    val agent: String,
    val image: String,
    val at: Instant,
)

class PullCounter(
    private val db: Db,
) {
    private val open = mutableListOf<OpenPull>()

    suspend fun count(
        pull: Event,
        broken: String?,
    ) {
        open.removeAll { it.at.plusSeconds(JOIN_SECONDS) < pull.at }
        val tag = pull.target.tag
        val image = if (tag == null) byDigest(pull, broken) ?: return else byTag(pull, tag, broken)
        open += OpenPull(pull.target.repository, pull.addr, pull.request.userAgent, image, pull.at)
    }

    private suspend fun byTag(
        pull: Event,
        tag: String,
        broken: String?,
    ): String {
        val repo = pull.target.repository
        db.write {
            Tags.update({ (Tags.repo eq repo) and (Tags.tag eq tag) }) { it[pullCount] = pullCount + 1 }
            record(pull, pull.target.digest, broken)
        }
        return pull.target.digest
    }

    private suspend fun byDigest(
        pull: Event,
        broken: String?,
    ): String? {
        val repo = pull.target.repository
        val digest = pull.target.digest
        val indexes =
            db.read {
                ImagePlatforms
                    .select(ImagePlatforms.indexDigest)
                    .where { ImagePlatforms.platformDigest eq digest }
                    .map { it[ImagePlatforms.indexDigest] }
            }
        val reached = indexes + digest
        if (open.any { it.repo == repo && it.addr == pull.addr && it.agent == pull.request.userAgent && it.image in reached }) return null
        return db.write {
            val tagged = RepoImages.select(RepoImages.digest).where { (RepoImages.repo eq repo) and (RepoImages.digest inList indexes) }
            val image = tagged.firstOrNull()?.get(RepoImages.digest) ?: digest
            RepoImages.update({ (RepoImages.repo eq repo) and (RepoImages.digest eq image) }) { it[pullCount] = pullCount + 1 }
            record(pull, image, broken)
            image
        }
    }
}
