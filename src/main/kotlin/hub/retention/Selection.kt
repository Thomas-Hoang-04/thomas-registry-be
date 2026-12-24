package hub.retention

import java.time.Instant
import java.time.temporal.ChronoUnit

private const val MAX_REMOVALS = 100

fun removals(
    tags: List<TagRow>,
    rule: RuleBody,
    now: Instant,
): List<TagRow> {
    val images = tags.filter { !it.artifact }.sortedWith(compareByDescending<TagRow> { it.pushedAt }.thenBy { it.tag })
    val keep = if (images.size == tags.size) maxOf(rule.keepNewest, 1) else rule.keepNewest
    val cutoff = rule.olderThanDays?.let { now.minus(it.toLong(), ChronoUnit.DAYS) }
    val protect = rule.protect.map(::glob)
    return images
        .drop(keep)
        .filter { tag -> protect.none { it.matches(tag.tag) } && (cutoff == null || tag.pushedAt < cutoff) }
        .reversed()
        .take(MAX_REMOVALS)
}

private fun glob(pattern: String) = Regex(pattern.split("*").joinToString(".*") { Regex.escape(it) })
