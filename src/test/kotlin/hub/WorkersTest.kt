package hub

import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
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
}
