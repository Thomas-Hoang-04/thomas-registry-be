package hub.http

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals

private const val HUB_ORIGIN = "https://hub.example.com"

class HttpTest {
    @Test
    fun `unknown route answers not_found`() =
        testApplication {
            application { plugins(HUB_ORIGIN) }
            val response = client.get("/api/nope")
            assertEquals(HttpStatusCode.NotFound, response.status)
            assertEquals("""{"code":"not_found","message":"Not found"}""", response.bodyAsText())
        }

    @Test
    fun `post without an origin is refused`() =
        testApplication {
            application { plugins(HUB_ORIGIN) }
            val response = client.post("/api/nope")
            assertEquals(HttpStatusCode.Forbidden, response.status)
            assertEquals("""{"code":"bad_origin","message":"Origin not allowed"}""", response.bodyAsText())
        }

    @Test
    fun `post from another origin is refused`() =
        testApplication {
            application { plugins(HUB_ORIGIN) }
            val response = client.post("/api/nope") { header(HttpHeaders.Origin, "https://evil.example.com") }
            assertEquals(HttpStatusCode.Forbidden, response.status)
        }

    @Test
    fun `post from the hub origin gets through`() =
        testApplication {
            application { plugins(HUB_ORIGIN) }
            val response = client.post("/api/nope") { header(HttpHeaders.Origin, HUB_ORIGIN) }
            assertEquals(HttpStatusCode.NotFound, response.status)
        }
}
