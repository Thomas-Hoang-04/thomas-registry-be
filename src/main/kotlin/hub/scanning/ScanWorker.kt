package hub.scanning

import org.slf4j.LoggerFactory

class ScanWorker(
    private val queue: ScanQueue,
    private val server: suspend () -> ServerStatus,
    private val check: suspend (repo: String, digest: String) -> Outcome,
) {
    private val log = LoggerFactory.getLogger(ScanWorker::class.java)

    suspend fun run() {
        while (true) {
            val next = queue.next() ?: return
            val status = server()
            if (!status.up) return
            val started = queue.start(next)
            val outcome = runCatching { check(started.repo, started.digest) }.getOrElse { unexpected(started, it) }
            queue.finish(started, outcome, status.dbUpdatedAt)
            log.info("Checked ${started.repo}@${started.digest}: ${summary(outcome)}")
        }
    }

    private fun unexpected(
        started: Check,
        e: Throwable,
    ): Outcome {
        log.error("The check of ${started.digest} broke", e)
        return Failed("scan_error")
    }
}

private fun summary(outcome: Outcome) =
    when (outcome) {
        is Checked -> "${outcome.findings.size} findings"
        is Failed -> outcome.error
        is Interrupted -> "interrupted, ${outcome.error}"
    }
