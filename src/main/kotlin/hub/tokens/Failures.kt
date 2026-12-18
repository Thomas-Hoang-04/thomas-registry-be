package hub.tokens

import java.time.Clock
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

private const val FAILURE_LIMIT = 30
private const val WINDOW_SECONDS = 60L

class Failures(
    private val clock: Clock,
) {
    private data class Window(
        val start: Instant,
        val count: Int,
    )

    private val windows = ConcurrentHashMap<String, Window>()

    fun blocked(addr: String) = (windows[addr]?.takeIf { live(it) }?.count ?: 0) >= FAILURE_LIMIT

    fun add(addr: String) {
        windows.compute(addr) { _, old -> old?.takeIf { live(it) }?.let { it.copy(count = it.count + 1) } ?: Window(clock.instant(), 1) }
    }

    fun prune() {
        windows.values.removeIf { !live(it) }
    }

    private fun live(window: Window) = window.start.plusSeconds(WINDOW_SECONDS) > clock.instant()
}
