package hub.system

import hub.catalog.GcStatus
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals

private const val SUMMARY = "1203 blobs marked, 17 blobs and 2 manifests eligible for deletion"

class GcTest {
    @TempDir
    lateinit var dir: Path

    private fun lastRun(json: String) = dir.resolve("last-run.json").writeText(json)

    @Test
    fun `no status file means no sweep yet`() {
        assertEquals(null, lastGc(dir))
    }

    @Test
    fun `a dry run reads its second number as the files it would remove`() {
        lastRun(
            """{"finishedAt":"2026-11-01T03:07:12+07:00","dryRun":1,"result":"ok","summary":"$SUMMARY",""" +
                """"usedAfter":"1.6G","nextRun":"2026-12-06T03:07:00+07:00"}""",
        )
        assertEquals(GcStatus("2026-11-01T03:07:12+07:00", true, "ok", 17, "2026-12-06T03:07:00+07:00"), lastGc(dir))
    }

    @Test
    fun `a failed sweep with no summary and no timer has no count and no next run`() {
        lastRun("""{"finishedAt":"2026-11-01T03:07:12+07:00","dryRun":0,"result":"failed","summary":"","usedAfter":"1.6G","nextRun":""}""")
        assertEquals(GcStatus("2026-11-01T03:07:12+07:00", false, "failed", null, null), lastGc(dir))
    }
}
