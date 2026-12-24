package hub

import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class WorkersTest {
    @Test
    fun `runs at once, then every period, and outlives a failed run`() =
        runTest {
            val errors = mutableListOf<String?>()
            val keep = CoroutineExceptionHandler { _, e -> errors += e.message }
            val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler) + keep)
            var runs = 0
            val worker =
                scope.every(15.minutes) {
                    runs++
                    if (runs == 1) error("first run failed")
                }
            delay(31.minutes)
            worker.cancel()
            assertEquals(3, runs)
            assertEquals(listOf<String?>("first run failed"), errors)
        }

    @Test
    fun `a nightly worker waits for the next 02h30, today's or tomorrow's, then runs once a night`() =
        runTest {
            assertEquals(listOf("2026-11-10T19:30:00Z", "2026-11-11T19:30:00Z"), nights("2026-11-10T18:00:00Z"))
            assertEquals(listOf("2026-11-11T19:30:00Z", "2026-11-12T19:30:00Z"), nights("2026-11-10T20:00:00Z"))
            assertEquals(
                listOf("2026-11-10T19:30:00Z", "2026-11-13T19:30:00Z", "2026-11-14T19:30:00Z"),
                nights("2026-11-10T18:00:00Z", paused = 60),
            )
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun TestScope.nights(
        start: String,
        paused: Long = 0,
    ): List<String> {
        val clock = TestClock(Instant.parse(start))
        var from = clock.now.minusMillis(currentTime)
        val runs = mutableListOf<String>()
        val worker =
            nightly(LocalTime.of(2, 30), ZoneId.of("Asia/Ho_Chi_Minh"), clock) {
                clock.now = from.plusMillis(currentTime)
                runs += clock.now.toString()
                if (runs.size == 1) from = from.plus(paused, ChronoUnit.HOURS)
                clock.now = from.plusMillis(currentTime)
            }
        delay(48.hours)
        worker.cancel()
        return runs
    }
}
