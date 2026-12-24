package hub

import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

private val log = LoggerFactory.getLogger("hub.Workers")

private val logFailure = CoroutineExceptionHandler { _, e -> log.error("Worker failed", e) }

fun workerScope() = CoroutineScope(SupervisorJob() + Dispatchers.Default + logFailure)

fun CoroutineScope.every(
    period: Duration,
    run: suspend () -> Unit,
) = launch {
    while (true) {
        supervisorScope { launch { run() } }
        delay(period)
    }
}

fun CoroutineScope.nightly(
    at: LocalTime,
    zone: ZoneId,
    clock: Clock,
    run: suspend () -> Unit,
) = launch {
    var next = clock.instant().atZone(zone).with(at)
    while (true) {
        while (next.toInstant() <= clock.instant()) next = next.plusDays(1)
        delay(clock.instant().until(next, ChronoUnit.MILLIS).milliseconds)
        supervisorScope { launch { run() } }
        next = next.plusDays(1)
    }
}
