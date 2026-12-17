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
    val target: Target,
    val addr: String,
    val agent: String,
    val at: Instant,
    val counted: Boolean,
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
        val counted = pull.request.method != "HEAD" || broken != null
        if (!counted && pull.target.tag == null) return
        val target = if (pull.target.tag == null) started(pull) ?: return else pull.target
        if (counted) add(pull.copy(target = target), broken)
        open += OpenPull(target, pull.addr, pull.request.userAgent, pull.at, counted)
    }

    private suspend fun started(pull: Event): Target? {
        val (repo, digest) = pull.target
        val indexes =
            db.read {
                ImagePlatforms
                    .select(ImagePlatforms.indexDigest)
                    .where { ImagePlatforms.platformDigest eq digest }
                    .map { it[ImagePlatforms.indexDigest] }
            }
        val last =
            open.lastOrNull {
                it.target.repository == repo && it.addr == pull.addr && it.agent == pull.request.userAgent &&
                    it.target.digest in indexes + digest
            }
        if (last != null) return last.target.takeUnless { last.counted }
        val tagged =
            db.read {
                RepoImages
                    .select(RepoImages.digest)
                    .where { (RepoImages.repo eq repo) and (RepoImages.digest inList indexes) }
                    .firstOrNull()
                    ?.get(RepoImages.digest)
            }
        return Target(repo, tagged ?: digest)
    }

    private suspend fun add(
        pull: Event,
        broken: String?,
    ) = db.write {
        val (repo, digest, tag) = pull.target
        if (tag == null) {
            RepoImages.update({ (RepoImages.repo eq repo) and (RepoImages.digest eq digest) }) { it[pullCount] = pullCount + 1 }
        } else {
            Tags.update({ (Tags.repo eq repo) and (Tags.tag eq tag) }) { it[pullCount] = pullCount + 1 }
        }
        record(pull, digest, broken)
    }
}
