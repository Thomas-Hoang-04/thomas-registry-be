package hub

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.supervisorScope
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("hub.Leader")

suspend fun lead(
    lock: SharedLock,
    work: suspend CoroutineScope.() -> Unit,
) = lock.withLock {
    log.info("This replica leads")
    supervisorScope(work)
}
