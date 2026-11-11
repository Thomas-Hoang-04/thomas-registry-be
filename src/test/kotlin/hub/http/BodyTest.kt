package hub.http

import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.request.receive
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.serialization.Serializable
import kotlin.test.Test
import kotlin.test.assertEquals

private const val HUB_ORIGIN = "https://hub.example.com"

@Serializable
private data class Name(
    val name: String,
)

class BodyTest {
    @Test
    fun `unreadable body answers bad_request`() =
        testApplication {
            application {
                plugins(HUB_ORIGIN)
                routing { post("/api/echo") { call.receive<Name>() } }
            }
            for (type in listOf(ContentType.Application.Json, ContentType.Text.Plain)) {
                val response =
                    client.post("/api/echo") {
                        header(HttpHeaders.Origin, HUB_ORIGIN)
                        contentType(type)
                        setBody("{not json")
                    }
                assertEquals(HttpStatusCode.BadRequest, response.status, "$type")
                assertEquals("""{"code":"bad_request","message":"Bad request"}""", response.bodyAsText())
            }
        }
}
