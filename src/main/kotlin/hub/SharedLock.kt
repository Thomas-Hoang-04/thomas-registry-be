package hub

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import kotlin.time.Duration.Companion.milliseconds

private val RETRY = 100.milliseconds

class SharedLock(
    private val path: Path,
) {
    private val mutex = Mutex()

    suspend fun <T> withLock(block: suspend () -> T): T =
        mutex.withLock {
            withContext(Dispatchers.IO) {
                FileChannel.open(path, CREATE, WRITE).use { file ->
                    while (file.tryLock() == null) delay(RETRY)
                    block()
                }
            }
        }
}
