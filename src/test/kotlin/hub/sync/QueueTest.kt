package hub.sync

import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class QueueTest {
    private val errors = mutableListOf<String?>()
    private val synced = mutableListOf<String>()

    private fun queue(test: suspend TestScope.(IndexQueue) -> Unit) =
        runTest {
            val keep = CoroutineExceptionHandler { _, e -> errors += e.message }
            val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler) + keep)
            test(IndexQueue(scope) { synced += it })
            scope.cancel()
        }

    @Test
    fun `runs one job at a time, in order, and outlives a failed job`() =
        queue { queue ->
            val log = mutableListOf<String>()
            queue.add {
                log += "sync starts"
                delay(10.seconds)
                log += "sync ends"
            }
            queue.add { error("event failed") }
            queue.add { log += "event" }
            delay(1.seconds)
            assertEquals(listOf("sync starts"), log)
            delay(10.seconds)
            assertEquals(listOf("sync starts", "sync ends", "event"), log)
            assertEquals(listOf<String?>("event failed"), errors)
        }

    @Test
    fun `syncs a repository 2 seconds after its last event`() =
        queue { queue ->
            queue.syncSoon("team/app")
            delay(1.seconds)
            queue.syncSoon("team/app")
            queue.syncSoon("team/tool")
            delay(1900.milliseconds)
            assertEquals(emptyList(), synced)
            delay(200.milliseconds)
            assertEquals(listOf("team/app", "team/tool"), synced)
        }
}
