package hub

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

class TestClock(
    var now: Instant,
) : Clock() {
    override fun instant() = now

    override fun getZone(): ZoneOffset = ZoneOffset.UTC

    override fun withZone(zone: ZoneId) = this
}
