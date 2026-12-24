package hub.retention

import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.test.Test
import kotlin.test.assertEquals

private val NOW = Instant.parse("2026-11-11T02:00:00Z")

private fun tag(
    name: String,
    daysAgo: Long,
    artifact: Boolean = false,
) = TagRow("team/app", name, NOW.minus(daysAgo, ChronoUnit.DAYS), false, artifact)

private fun names(
    tags: List<TagRow>,
    rule: RuleBody,
) = removals(tags, rule, NOW).map { it.tag }

class SelectionTest {
    @Test
    fun `the newest are kept, then protected and recent tags, and the rest go oldest first`() {
        val tags = listOf(tag("a", 1), tag("b", 40), tag("latest", 50), tag("c", 60), tag("v2", 70), tag("d", 10), tag("sig", 90, true))
        assertEquals(listOf("c", "b"), names(tags, RuleBody("live", 2, 30, listOf("latest", "v*"))))
        assertEquals(listOf("c", "b", "d"), names(tags, RuleBody("live", 1, null, listOf("latest", "v*"))))
    }

    @Test
    fun `tags pushed at the same moment are kept by name, and a tag exactly as old as the limit stays`() {
        val together = listOf(tag("c", 5), tag("a", 5), tag("b", 5))
        assertEquals(listOf("c", "b"), names(together, RuleBody("live", 1, null, emptyList())))
        val edge = listOf(tag("new", 1), tag("day30", 30), tag("day31", 31))
        assertEquals(listOf("day31"), names(edge, RuleBody("live", 1, 30, emptyList())))
    }

    @Test
    fun `a repository keeps its last tag, unless an artifact tag stays`() {
        assertEquals(listOf("b"), names(listOf(tag("a", 1), tag("b", 2)), RuleBody("live", 0, null, emptyList())))
        assertEquals(listOf("b", "a"), names(listOf(tag("a", 1), tag("b", 2), tag("sig", 3, true)), RuleBody("live", 0, null, emptyList())))
    }

    @Test
    fun `a run stops after 100 removals, the oldest first`() {
        val tags = (1..150L).map { tag("t$it", it) }
        val gone = names(tags, RuleBody("live", 0, null, emptyList()))
        assertEquals(100, gone.size)
        assertEquals(listOf("t150", "t51"), listOf(gone.first(), gone.last()))
    }
}
