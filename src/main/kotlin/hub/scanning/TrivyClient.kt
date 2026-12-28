package hub.scanning

import hub.tokens.Access
import hub.tokens.TokenSigner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.net.URI
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

private val CHECK_LIMIT = 10.minutes
private val CLIENT_LIMIT = CHECK_LIMIT + 1.minutes
private const val CACHE_DIR = "/trivy"
private const val TEMP_DIR = "/trivy/tmp"
private const val MEMORY = "512MiB"
private const val SECRET_CONFIG = "/app/trivy.yaml"
private const val SIGKILL_EXIT = 137
private const val NOT_READ = "unable to find the specified image"

sealed interface Outcome

data class Checked(
    val findings: List<Finding>,
) : Outcome

data class Failed(
    val error: String,
) : Outcome

data class Interrupted(
    val error: String,
) : Outcome

class TrivyClient(
    private val server: TrivyServer,
    private val serverUrl: String,
    private val serverToken: String,
    registryUrl: String,
    private val user: String,
    private val signer: TokenSigner,
    private val binary: String = "trivy",
    private val limit: Duration = CHECK_LIMIT,
    private val temp: Path = Path(TEMP_DIR),
) {
    private val registry = URI(registryUrl).authority
    private val log = LoggerFactory.getLogger(TrivyClient::class.java)

    suspend fun check(
        repo: String,
        digest: String,
    ): Outcome =
        coroutineScope {
            val process =
                withContext(Dispatchers.IO) {
                    start(command(repo, digest))
                }
            val report = async(Dispatchers.IO) { process.inputReader().readText() }
            val message = async(Dispatchers.IO) { process.errorReader().readText() }
            val ended = withTimeoutOrNull(limit) { process.onExit().await() }
            process.toHandle().destroyForcibly()
            when (ended?.exitValue()) {
                null -> Failed("timeout")
                0 -> Checked(findings(report.await()))
                SIGKILL_EXIT -> Interrupted("scan_error")
                else -> failure(digest, message.await())
            }
        }

    @OptIn(ExperimentalPathApi::class)
    private fun start(command: List<String>): Process {
        temp.deleteRecursively()
        temp.createDirectories()
        return ProcessBuilder(command).apply { environment() += mapOf("TMPDIR" to "$temp", "GOMEMLIMIT" to MEMORY) }.start()
    }

    private suspend fun failure(
        digest: String,
        message: String,
    ): Outcome {
        log.warn("Trivy couldn't check $digest: $message")
        return when {
            !server.up() -> Interrupted("scanner_down")
            NOT_READ in message -> Failed("pull_failed")
            else -> Failed("scan_error")
        }
    }

    private fun command(
        repo: String,
        digest: String,
    ): List<String> {
        val pull = signer.sign(user, listOf(Access("repository", repo, listOf("pull"))), CHECK_LIMIT.inWholeSeconds)
        return buildList {
            addAll(
                listOf(
                    this@TrivyClient.binary,
                    "image",
                    "--server",
                    this@TrivyClient.serverUrl,
                    "--token",
                    this@TrivyClient.serverToken,
                    "--registry-token",
                    pull,
                ),
            )
            addAll(listOf("--image-src", "remote", "--insecure", "--cache-dir", CACHE_DIR))
            addAll(listOf("--scanners", "vuln,secret", "--image-config-scanners", "secret", "--secret-config", SECRET_CONFIG))
            addAll(listOf("--skip-java-db-update", "--offline-scan", "--skip-version-check", "--disable-telemetry", "--parallel", "1"))
            addAll(
                listOf(
                    "--timeout",
                    "${CLIENT_LIMIT.inWholeSeconds}s",
                    "--format",
                    "json",
                    "--quiet",
                    "${this@TrivyClient.registry}/$repo@$digest",
                ),
            )
        }
    }
}
