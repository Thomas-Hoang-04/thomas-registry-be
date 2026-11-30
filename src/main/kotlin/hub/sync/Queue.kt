package hub.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlin.time.Duration.Companion.seconds

private val DEBOUNCE = 2.seconds

class IndexQueue(
    private val scope: CoroutineScope,
    private val syncRepo: suspend (String) -> Unit,
) {
    private val jobs = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val waiting = mutableMapOf<String, Job>()

    init {
        scope.launch {
            for (job in jobs) supervisorScope { launch { job() } }
        }
    }

    fun add(job: suspend () -> Unit) {
        jobs.trySend(job)
    }

    fun syncSoon(repo: String) {
        waiting[repo]?.cancel()
        waiting[repo] =
            scope.launch {
                delay(DEBOUNCE)
                add { syncRepo(repo) }
            }
    }
}
