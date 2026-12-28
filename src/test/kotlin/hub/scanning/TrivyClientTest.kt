package hub.scanning

import hub.testSigner
import io.ktor.client.engine.cio.CIO
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.Base64
import kotlin.io.path.createDirectories
import kotlin.io.path.readLines
import kotlin.io.path.readText
import kotlin.io.path.setPosixFilePermissions
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import java.nio.file.attribute.PosixFilePermissions.fromString as permissions

private const val NOT_FOUND = """FATAL Fatal error run error: unable to find the specified image "registry:5000/team/app" in ["remote"]"""

class TrivyClientTest {
    @TempDir
    lateinit var dir: Path

    private var up = true
    private val server =
        TrivyServer(MockEngine { respond("{}", if (up) HttpStatusCode.OK else HttpStatusCode.BadGateway) }, "http://trivy:4954")

    private fun check(
        script: String,
        limit: Duration = 1.minutes,
    ): Outcome {
        val binary = dir.resolve("trivy")
        binary.writeText("#!/bin/sh\n$script\n")
        binary.setPosixFilePermissions(permissions("rwx------"))
        val client =
            TrivyClient(
                server,
                "http://trivy:4954",
                "trivy-token",
                "http://registry:5000",
                "hub-bot",
                testSigner,
                binary.toString(),
                limit,
                dir.resolve("tmp"),
            )
        return runBlocking { client.check("team/app", "sha256:3333") }
    }

    @Test
    fun `a check hands Trivy the image and a 10-minute pull token, and reads its report`() {
        val args = dir.resolve("args")
        assertEquals(Checked(emptyList()), check($$"""printf '%s\n' "$@" > $${args}; echo '{"SchemaVersion":2}'"""))
        val sent = args.readLines()
        assertEquals("registry:5000/team/app@sha256:3333", sent.last())
        assertEquals("vuln,secret", sent[sent.indexOf("--scanners") + 1])
        assertEquals("660s", sent[sent.indexOf("--timeout") + 1])
        val claims = String(Base64.getUrlDecoder().decode(sent[sent.indexOf("--registry-token") + 1].split(".")[1]))
        val token = Json.parseToJsonElement(claims).jsonObject
        assertEquals("hub-bot", token.getValue("sub").jsonPrimitive.content)
        assertEquals("""[{"type":"repository","name":"team/app","actions":["pull"]}]""", token.getValue("access").toString())
        assertEquals(600, token.getValue("exp").jsonPrimitive.long - token.getValue("iat").jsonPrimitive.long)
    }

    @Test
    fun `a check starts with an empty folder on disk for its files, and a memory limit`() {
        val temp = dir.resolve("tmp")
        temp.createDirectories().resolve("left").writeText("by a killed check")
        val seen = dir.resolve("seen")
        check($$"""echo "$(ls $TMPDIR) $TMPDIR $GOMEMLIMIT" > $${seen}; echo '{"SchemaVersion":2}'""")
        assertEquals(" $temp 512MiB", seen.readText().trimEnd())
    }

    @Test
    fun `a failed check says why`() {
        assertEquals(Failed("pull_failed"), check("echo '$NOT_FOUND' >&2; exit 1"))
        assertEquals(Failed("scan_error"), check("echo 'FATAL out of ideas' >&2; exit 1"))
        assertEquals(Failed("timeout"), check("exec sleep 60", 200.milliseconds))
    }

    @Test
    fun `a killed client or a lost server interrupts the check`() {
        assertEquals(Interrupted("scan_error"), check("kill -9 $$"))
        up = false
        assertEquals(Interrupted("scanner_down"), check("exit 1"))
    }

    @Test
    fun `the server is down when its name doesn't resolve or its port is closed`() =
        runBlocking {
            assertEquals(false, TrivyServer(CIO.create(), "http://trivy.invalid:4954").up())
            assertEquals(false, TrivyServer(CIO.create(), "http://127.0.0.1:1").up())
        }
}
