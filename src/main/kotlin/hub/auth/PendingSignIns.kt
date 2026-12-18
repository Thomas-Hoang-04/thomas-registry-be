package hub.auth

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

const val PENDING_MINUTES = 5L
private const val WRONG_CODE_LIMIT = 5

class PendingSignIns(
    private val clock: Clock,
) {
    private data class Pending(
        val username: String,
        val expiresAt: Instant,
        val wrongCodes: Int = 0,
    )

    private val pending = ConcurrentHashMap<String, Pending>()

    fun start(username: String): String {
        val id = newId()
        pending[id] = Pending(username, clock.instant().plus(Duration.ofMinutes(PENDING_MINUTES)))
        return id
    }

    fun username(id: String): String? = pending[id]?.takeIf { it.expiresAt > clock.instant() }?.username

    fun wrongCode(id: String) {
        pending.computeIfPresent(id) { _, it -> it.copy(wrongCodes = it.wrongCodes + 1).takeIf { it.wrongCodes < WRONG_CODE_LIMIT } }
    }

    fun end(id: String) {
        pending.remove(id)
    }

    fun prune() {
        val now = clock.instant()
        pending.values.removeIf { it.expiresAt <= now }
    }
}
