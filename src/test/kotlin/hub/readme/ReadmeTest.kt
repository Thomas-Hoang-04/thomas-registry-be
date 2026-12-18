package hub.readme

import hub.TestClock
import hub.auth.AuthService
import hub.auth.authPlugins
import hub.auth.authRoutes
import hub.contract
import hub.db.Db
import hub.db.Migrations
import hub.db.connect
import hub.db.scalar
import hub.db.update
import hub.htpasswdOf
import hub.http.plugins
import hub.registry.RegistryClient
import hub.registry.registryHttp
import hub.skipTwoStepSetup
import hub.sync.FakeRegistry
import hub.sync.SyncService
import hub.testSigner
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.Connection
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

private const val HUB_ORIGIN = "https://hub.example.com"
private const val SIGN_KEY = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
private const val ENCRYPT_KEY = "000102030405060708090a0b0c0d0e0f"
private const val TOOL = "/api/readme/team/tool"
private const val TOOL_IMAGES = "/api/readme-images/team/tool"
private const val MINH_PUSHED_TOOL = "UPDATE tags SET pushed_by = 'minh' WHERE repo = 'team/tool'"
private const val NINETEEN_MB_USED =
    """
    INSERT INTO readme_images (id, repo, media_type, bytes, size_bytes, uploaded_by, uploaded_at)
    VALUES ('seed', 'team/tool', 'image/png', x'89504e47', 19000000, 'minh', '2026-11-12T07:00:00Z')
    """
private const val SVG = """<svg xmlns="http://www.w3.org/2000/svg"><script>alert(1)</script></svg>"""
private const val PNG = "89504e470d0a1a0a"
private val START = Instant.parse("2026-11-12T07:00:00Z")

private fun png(size: Int) = PNG.hexToByteArray().copyOf(size)

private fun readme(markdown: String) = """{"markdown":"$markdown"}""".encodeToByteArray()

class ReadmeTest {
    @TempDir
    lateinit var dir: Path

    private val clock = TestClock(START)
    private lateinit var database: Database

    private fun write(sql: String) = transaction(database) { (connection.connection as Connection).update(sql) }

    private fun query(sql: String) = transaction(database) { (connection.connection as Connection).scalar(sql) }

    private fun hub(test: suspend ApplicationTestBuilder.() -> Unit) =
        testApplication {
            database = connect(dir.resolve("hub.db").toString())
            Migrations.apply(database)
            skipTwoStepSetup(database)
            val db = Db(database)
            val registry = RegistryClient(registryHttp(FakeRegistry().engine, "0.7.0"), "http://registry:5000", "hub-bot", testSigner)
            SyncService(db, registry, clock).run()
            write(MINH_PUSHED_TOOL)
            val auth =
                AuthService(db, htpasswdOf(dir, "thomas", "minh", "kim"), setOf("thomas"), setOf("hub-bot"), "registry.example.com", clock)
            application {
                plugins(HUB_ORIGIN)
                authPlugins(SIGN_KEY, ENCRYPT_KEY, auth)
                routing {
                    authRoutes(auth)
                    readmeRoutes(ReadmeService(db, clock))
                }
            }
            test()
        }

    private suspend fun HttpClient.signIn(username: String): String =
        request("/api/auth/login") {
            method = HttpMethod.Post
            header(HttpHeaders.Origin, HUB_ORIGIN)
            contentType(ContentType.Application.Json)
            setBody("""{"username":"$username","password":"right"}""")
        }.headers[HttpHeaders.SetCookie]!!.substringBefore(";")

    private suspend fun HttpClient.read(
        path: String,
        cookie: String,
    ): HttpResponse = get(path) { header(HttpHeaders.Cookie, cookie) }

    private suspend fun HttpClient.send(
        method: HttpMethod,
        path: String,
        cookie: String,
        body: ByteArray = ByteArray(0),
        type: ContentType = ContentType.Application.Json,
    ): HttpResponse =
        request(path) {
            this.method = method
            header(HttpHeaders.Cookie, cookie)
            header(HttpHeaders.Origin, HUB_ORIGIN)
            contentType(type)
            setBody(body)
        }

    private suspend fun HttpClient.upload(cookie: String): ReadmeImage =
        Json.decodeFromString(send(HttpMethod.Post, TOOL_IMAGES, cookie, png(100), ContentType.Image.PNG).bodyAsText())

    @Test
    fun `a pusher writes the README, everyone reads it, and a member with no tag here can't change it`() =
        hub {
            val minh = client.signIn("minh")
            val kim = client.signIn("kim")
            assertEquals("""{"markdown":null,"updatedBy":null,"updatedAt":null,"canEdit":true}""", client.read(TOOL, minh).bodyAsText())
            assertEquals(HttpStatusCode.NoContent, client.send(HttpMethod.Put, TOOL, minh, readme("# Tool")).status)
            val body = client.read(TOOL, client.signIn("thomas")).bodyAsText()
            contract("readme", body)
            assertEquals("""{"markdown":"# Tool","updatedBy":"minh","updatedAt":"2026-11-12T07:00:00Z","canEdit":true}""", body)
            assertEquals(
                """{"markdown":"# Tool","updatedBy":"minh","updatedAt":"2026-11-12T07:00:00Z","canEdit":false}""",
                client.read(TOOL, kim).bodyAsText(),
            )
            val refused = client.send(HttpMethod.Put, TOOL, kim, readme("# Mine"))
            assertEquals(HttpStatusCode.Forbidden, refused.status)
            assertEquals(
                """{"code":"not_owner","message":"Only an admin or someone who pushed here can change this"}""",
                refused.bodyAsText(),
            )
            assertEquals(HttpStatusCode.NotFound, client.read("/api/readme/team/nothing", kim).status)
            assertEquals(
                "1 minh",
                query("SELECT COUNT(*) || ' ' || actor FROM activity WHERE action = 'edit_readme' AND repo = 'team/tool'"),
            )
        }

    @Test
    fun `a README of exactly 1,000,000 bytes saves, one byte more is refused, and a delete clears it`() =
        hub {
            val thomas = client.signIn("thomas")
            assertEquals(HttpStatusCode.NoContent, client.send(HttpMethod.Put, TOOL, thomas, readme("a".repeat(1_000_000))).status)
            val tooLarge = """{"code":"readme_too_large","message":"A README can be up to 1,000,000 bytes"}"""
            assertEquals(tooLarge, client.send(HttpMethod.Put, TOOL, thomas, readme("a".repeat(1_000_001))).bodyAsText())
            assertEquals(tooLarge, client.send(HttpMethod.Put, TOOL, thomas, readme("ă".repeat(500_001))).bodyAsText())
            assertEquals(tooLarge, client.send(HttpMethod.Put, TOOL, thomas, ByteArray(3_000_000)).bodyAsText())
            val unreadable = client.send(HttpMethod.Put, TOOL, thomas, "{not json".encodeToByteArray())
            assertEquals("""{"code":"bad_request","message":"Bad request"}""", unreadable.bodyAsText())
            assertEquals(HttpStatusCode.NoContent, client.send(HttpMethod.Delete, TOOL, thomas).status)
            assertEquals("""{"markdown":null,"updatedBy":null,"updatedAt":null,"canEdit":true}""", client.read(TOOL, thomas).bodyAsText())
        }

    @Test
    fun `an image is typed by its first bytes and served so a browser runs nothing in it`() =
        hub {
            val minh = client.signIn("minh")
            val svg = client.send(HttpMethod.Post, TOOL_IMAGES, minh, SVG.encodeToByteArray(), ContentType.Image.SVG)
            assertEquals("""{"code":"image_type","message":"Use a PNG, JPEG, GIF or WebP image"}""", svg.bodyAsText())
            val posted = client.send(HttpMethod.Post, TOOL_IMAGES, minh, png(1_000), ContentType.Image.SVG)
            assertEquals(HttpStatusCode.Created, posted.status)
            val body = posted.bodyAsText()
            contract("readme-image", body)
            val image = Json.decodeFromString<ReadmeImage>(body)
            assertEquals("/api/readme-images/${image.id} 32 1000", "${image.url} ${image.id.length} ${image.sizeBytes}")
            val served = client.read(image.url, client.signIn("kim"))
            assertEquals(
                listOf("image/png", "nosniff", "default-src 'none'; sandbox", "private, max-age=31536000, immutable"),
                listOf(HttpHeaders.ContentType, "X-Content-Type-Options", "Content-Security-Policy", HttpHeaders.CacheControl).map {
                    served.headers[it]
                },
            )
            assertEquals(1_000, served.bodyAsBytes().size)
            assertEquals(HttpStatusCode.NotFound, client.read("/api/readme-images/nothing", minh).status)
        }

    @Test
    fun `an image stops at 2 MB, a repository's images at 20 MB, and a member with no tag here can't add one`() =
        hub {
            write(NINETEEN_MB_USED)
            val minh = client.signIn("minh")
            val big = client.send(HttpMethod.Post, TOOL_IMAGES, minh, png(2_000_001), ContentType.Image.PNG)
            assertEquals("""{"code":"image_too_large","message":"An image can be up to 2,000,000 bytes"}""", big.bodyAsText())
            val full = client.send(HttpMethod.Post, TOOL_IMAGES, minh, png(1_000_001), ContentType.Image.PNG)
            assertEquals(HttpStatusCode.Conflict, full.status)
            assertEquals("""{"code":"image_quota","message":"This repository's README images are full"}""", full.bodyAsText())
            assertEquals(
                HttpStatusCode.Created,
                client.send(HttpMethod.Post, TOOL_IMAGES, minh, png(1_000_000), ContentType.Image.PNG).status,
            )
            val kim = client.send(HttpMethod.Post, TOOL_IMAGES, client.signIn("kim"), png(100), ContentType.Image.PNG)
            assertEquals(HttpStatusCode.Forbidden, kim.status)
        }

    @Test
    fun `a save keeps an image it doesn't mention for a day, then drops it, and a delete drops them all`() =
        hub {
            val minh = client.signIn("minh")
            val kept = client.upload(minh)
            val dropped = client.upload(minh)
            client.send(HttpMethod.Put, TOOL, minh, readme("![shot](${kept.url})"))
            assertEquals("2", query("SELECT COUNT(*) FROM readme_images"))
            clock.now = START + Duration.ofHours(25)
            val later = client.signIn("minh")
            client.send(HttpMethod.Put, TOOL, later, readme("![shot](${kept.url})"))
            assertEquals(kept.id, query("SELECT group_concat(id) FROM readme_images"))
            assertEquals(HttpStatusCode.NotFound, client.read(dropped.url, later).status)
            client.send(HttpMethod.Delete, TOOL, later)
            assertEquals("0", query("SELECT COUNT(*) FROM readme_images"))
        }
}
