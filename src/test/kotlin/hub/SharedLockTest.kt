package hub

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class SharedLockTest {
    @TempDir
    lateinit var dir: Path

    @Test
    fun `a replica waits for the one that leads, and takes over when it is killed`() =
        runBlocking {
            val path = dir.resolve("leader.lock")
            val java = "${System.getProperty("java.home")}/bin/java"
            val other =
                withContext(Dispatchers.IO) {
                    ProcessBuilder(java, "-cp", System.getProperty("java.class.path"), "hub.HoldLockKt", "$path").start()
                }
            assertEquals(
                "held",
                withContext(Dispatchers.IO) {
                    other.inputReader().readLine()
                },
            )
            val led = CompletableDeferred<Unit>()
            val replica = launch { lead(SharedLock(path)) { led.complete(Unit) } }
            assertEquals(null, withTimeoutOrNull(300.milliseconds) { led.await() })
            other.destroyForcibly()
            withTimeout(5.seconds) { led.await() }
            replica.join()
        }
}
