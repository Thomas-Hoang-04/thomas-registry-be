package hub.system

import hub.catalog.GcStatus
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Path
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import kotlin.io.path.exists
import kotlin.io.path.readText

private const val LAST_RUN = "last-run.json"
private val NUMBER = Regex("""\d+""")
private val json = Json { ignoreUnknownKeys = true }

@Serializable
private data class LastRun(
    val finishedAt: String,
    val dryRun: Int,
    val result: String,
    val summary: String,
    val nextRun: String,
)

fun lastGc(dir: Path): GcStatus? {
    val file = dir.resolve(LAST_RUN)
    if (!file.exists()) return null
    val run = json.decodeFromString<LastRun>(file.readText())
    return GcStatus(
        finishedAt = time(run.finishedAt),
        dryRun = run.dryRun == 1,
        result = run.result,
        removedFiles =
            NUMBER
                .findAll(run.summary)
                .elementAtOrNull(1)
                ?.value
                ?.toInt(),
        nextRun = run.nextRun.ifEmpty { null }?.let(::time),
    )
}

private fun time(value: String) = DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(OffsetDateTime.parse(value))
