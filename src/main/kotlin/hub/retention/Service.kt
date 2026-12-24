package hub.retention

import hub.auth.User
import hub.db.Db
import hub.db.RetentionRules
import hub.db.rows
import hub.http.ApiException
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.upsert
import java.sql.ResultSet
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit

const val DEFAULT_RULE = "_default"
private const val GENERAL = "general"
private const val CUSTOM = "custom"
private const val LIVE = "live"
private val MODES = setOf("preview", LIVE)
private const val TAGS =
    """
    SELECT t.repo, t.tag, coalesce(t.pushed_at, t.first_seen_at), t.pushed_at IS NULL, i.kind = 'artifact'
    FROM tags t JOIN images i ON i.digest = t.digest
    """

class RetentionService(
    private val db: Db,
    private val clock: Clock,
) {
    suspend fun rules(): Rules =
        db.read {
            val all = RetentionRules.selectAll().orderBy(RetentionRules.scope).associate { it[RetentionRules.scope] to rule(it) }
            Rules(all.getValue(DEFAULT_RULE), all.filterKeys { it != DEFAULT_RULE }.map { (name, rule) -> rule.named(name) })
        }

    suspend fun save(
        admin: User,
        name: String,
        body: RuleBody,
    ) {
        requireValid(body)
        val now = clock.instant().truncatedTo(ChronoUnit.SECONDS).toString()
        db.write {
            RetentionRules.upsert(RetentionRules.scope) {
                it[scope] = name
                it[mode] = body.mode
                it[keepNewest] = body.keepNewest
                it[olderThanDays] = body.olderThanDays
                it[protect] = Json.encodeToString(body.protect)
                it[updatedBy] = admin.name
                it[updatedAt] = now
            }
        }
    }

    suspend fun delete(name: String) {
        db.write { RetentionRules.deleteWhere { (scope eq name) and (scope neq DEFAULT_RULE) } }
    }

    suspend fun preview(
        name: String,
        body: RuleBody,
    ): List<Removal> {
        requireValid(body)
        val now = clock.instant()
        return db.read {
            if (name == DEFAULT_RULE) {
                judgeAll(body, customRules(), now)
            } else {
                judge(rows("$TAGS WHERE t.repo = ?", name, map = ::tagRow), body, CUSTOM, now)
            }
        }
    }

    suspend fun live(): List<Removal> {
        val now = clock.instant()
        return db.read {
            val custom = customRules()
            val general = rule(RetentionRules.selectAll().where { RetentionRules.scope eq DEFAULT_RULE }.single()).body()
            judgeAll(general, custom, now).filter { (custom[it.repo] ?: general).mode == LIVE }
        }
    }
}

private fun customRules(): Map<String, RuleBody> =
    RetentionRules
        .selectAll()
        .where { RetentionRules.scope neq DEFAULT_RULE }
        .associate { it[RetentionRules.scope] to rule(it).body() }

private fun JdbcTransaction.judgeAll(
    general: RuleBody,
    custom: Map<String, RuleBody>,
    now: Instant,
) = rows(TAGS, map = ::tagRow).groupBy { it.repo }.toSortedMap().flatMap { (repo, tags) ->
    custom[repo]?.let { judge(tags, it, CUSTOM, now) } ?: judge(tags, general, GENERAL, now)
}

private fun judge(
    tags: List<TagRow>,
    rule: RuleBody,
    label: String,
    now: Instant,
) = removals(tags, rule, now).map { Removal(it.repo, it.tag, it.pushedAt.toString(), it.approximate, label) }

private fun requireValid(body: RuleBody) {
    if (body.mode !in MODES || body.keepNewest < 0 || (body.olderThanDays ?: 1) < 1) {
        throw ApiException(HttpStatusCode.BadRequest, "bad_request", "Bad request")
    }
}

private fun rule(row: ResultRow) =
    Rule(
        row[RetentionRules.mode],
        row[RetentionRules.keepNewest],
        row[RetentionRules.olderThanDays],
        Json.decodeFromString(row[RetentionRules.protect]),
        row[RetentionRules.updatedBy],
        row[RetentionRules.updatedAt],
    )

private fun tagRow(rs: ResultSet) =
    TagRow(rs.getString(1), rs.getString(2), Instant.parse(rs.getString(3)), rs.getBoolean(4), rs.getBoolean(5))
