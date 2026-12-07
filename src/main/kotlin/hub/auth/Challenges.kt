package hub.auth

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import com.yubico.webauthn.data.ByteArray as Bytes

const val CHALLENGE_MINUTES = 5L

class Challenges<T : Any>(
    private val clock: Clock,
) {
    private val pending = ConcurrentHashMap<String, Pair<T, Instant>>()

    fun put(
        challenge: Bytes,
        request: T,
    ) {
        pending[challenge.base64Url] = request to clock.instant().plus(Duration.ofMinutes(CHALLENGE_MINUTES))
    }

    fun take(challenge: Bytes): T? = pending.remove(challenge.base64Url)?.takeIf { it.second > clock.instant() }?.first

    fun prune() {
        val now = clock.instant()
        pending.values.removeIf { it.second <= now }
    }
}
