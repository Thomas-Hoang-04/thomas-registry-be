package hub.scanning

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

private const val VERSION =
    """{"Version":"0.76.1","VulnerabilityDB":{"Version":2,"NextUpdate":"2026-11-13T00:31:15.123Z",""" +
        """"UpdatedAt":"2026-11-12T00:31:15.123456789Z","DownloadedAt":"2026-11-12T01:02:03.4Z"}}"""

class TrivyServerTest {
    private fun status(
        answer: String,
        code: HttpStatusCode = HttpStatusCode.OK,
    ) = runBlocking { TrivyServer(MockEngine { respond(answer, code) }, "http://trivy:4954").status() }

    @Test
    fun `the server says when its database was updated, once it has one`() {
        assertEquals(ServerStatus(true, "2026-11-12T00:31:15Z"), status(VERSION))
        assertEquals(ServerStatus(true, null), status("""{"Version":"0.76.1"}"""))
        assertEquals(ServerStatus(false, null), status("", HttpStatusCode.BadGateway))
    }
}
