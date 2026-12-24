package hub.retention

import kotlinx.serialization.Serializable
import java.time.Instant

@Serializable
data class Rule(
    val mode: String,
    val keepNewest: Int,
    val olderThanDays: Int?,
    val protect: List<String>,
    val updatedBy: String?,
    val updatedAt: String?,
)

@Serializable
data class RepoRule(
    val name: String,
    val mode: String,
    val keepNewest: Int,
    val olderThanDays: Int?,
    val protect: List<String>,
    val updatedBy: String?,
    val updatedAt: String?,
)

@Serializable
data class Rules(
    val default: Rule,
    val repos: List<RepoRule>,
)

@Serializable
data class RuleBody(
    val mode: String,
    val keepNewest: Int,
    val olderThanDays: Int?,
    val protect: List<String>,
)

@Serializable
data class Removal(
    val repo: String,
    val tag: String,
    val pushedAt: String,
    val approximate: Boolean,
    val rule: String,
)

class TagRow(
    val repo: String,
    val tag: String,
    val pushedAt: Instant,
    val approximate: Boolean,
    val artifact: Boolean,
)

fun Rule.named(name: String) = RepoRule(name, mode, keepNewest, olderThanDays, protect, updatedBy, updatedAt)

fun Rule.body() = RuleBody(mode, keepNewest, olderThanDays, protect)
