package hub

import kotlinx.coroutines.awaitCancellation
import kotlin.io.path.Path

suspend fun main(args: Array<String>) {
    SharedLock(Path(args.single())).withLock {
        println("held")
        awaitCancellation()
    }
}
