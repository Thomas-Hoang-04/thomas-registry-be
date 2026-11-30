package hub.events

import hub.db.Db
import hub.db.Migrations
import hub.db.connect
import hub.db.scalar
import hub.sync.IndexQueue
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.Connection
import kotlin.test.Test
import kotlin.test.assertEquals

private const val TOKEN = "events-token"
private val ENVELOPE_TYPE = ContentType.parse("application/vnd.docker.distribution.events.v2+json")
private const val ENVELOPE =
    """{"events":[{
        "id":"9a1c1f0e-5d0b-4f0a-8a53-4d2a7a3f6c11","timestamp":"2026-11-12T03:00:05.123456789Z","action":"push",
        "target":{"mediaType":"application/vnd.oci.image.index.v1+json","digest":"sha256:7777","size":1609,"length":1609,
            "repository":"team/app","url":"http://registry:5000/v2/team/app/manifests/sha256:7777","tag":"2.0.0"},
        "request":{"id":"4d1b2c3a-1111-2222-3333-444455556666","addr":"203.0.113.7:51000","host":"registry.example.com",
            "method":"PUT","useragent":"docker/27.3.1 go/go1.22.7 os/linux arch/arm64"},
        "actor":{"name":"minh"},
        "source":{"addr":"0f3a5c2d9b1e:5000","instanceID":"c8d7e6f5-aaaa-bbbb-cccc-ddddeeeeffff"}
    },{
        "id":"9a1c1f0e-5d0b-4f0a-8a53-4d2a7a3f6c12","timestamp":"2026-11-12T10:00:09.5+07:00","action":"delete",
        "target":{"mediaType":"","digest":"","size":0,"repository":"team/app","tag":"old"},
        "request":{"id":"4d1b2c3a-1111-2222-3333-444455556667","addr":"172.28.0.9","host":"registry:5000","method":"DELETE"},
        "actor":{},
        "source":{"addr":"0f3a5c2d9b1e:5000","instanceID":"c8d7e6f5-aaaa-bbbb-cccc-ddddeeeeffff"}
    }]}"""

class EventRoutesTest {
    @TempDir
    lateinit var dir: Path

    private fun post(
        token: String?,
        expected: HttpStatusCode,
        rows: String,
    ) = testApplication {
        val database = connect(dir.resolve("hub.db").toString())
        Migrations.apply(database)
        val db = Db(database)
        val scope = CoroutineScope(Dispatchers.Default)
        val queue = IndexQueue(scope) {}
        val rules = BotRules("172.28.0.0/24", HUB_AGENT, TRIVY_AGENT)
        application {
            eventPlugins(TOKEN)
            routing { eventRoutes(queue, EventService(db, "hub-bot", rules, PullCounter(db), queue)) }
        }
        val response =
            client.post("/events") {
                token?.let { bearerAuth(it) }
                contentType(ENVELOPE_TYPE)
                setBody(ENVELOPE)
            }
        assertEquals(expected, response.status)
        val applied = CompletableDeferred<Unit>()
        queue.add { applied.complete(Unit) }
        applied.await()
        scope.cancel()
        val row = "at || ' ' || action || ' ' || tag || ' ' || actor || ' ' || source_addr"
        val activity = "SELECT coalesce(group_concat($row, ', '), '') FROM activity"
        assertEquals(rows, transaction(database) { (connection.connection as Connection).scalar(activity) })
    }

    @Test
    fun `the registry's envelope is applied in order`() =
        post(TOKEN, HttpStatusCode.OK, "2026-11-12T03:00:05Z push 2.0.0 minh 203.0.113.7, 2026-11-12T03:00:09Z delete old  172.28.0.9")

    @Test
    fun `a wrong token is refused and nothing is applied`() = post("events-tokem", HttpStatusCode.Unauthorized, "")

    @Test
    fun `a missing token is refused and nothing is applied`() = post(null, HttpStatusCode.Unauthorized, "")
}
