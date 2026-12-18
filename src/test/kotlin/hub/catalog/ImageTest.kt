package hub.catalog

import hub.TestClock
import hub.auth.AuthService
import hub.auth.authPlugins
import hub.auth.authRoutes
import hub.contract
import hub.db.Db
import hub.db.Migrations
import hub.db.connect
import hub.db.update
import hub.htpasswdOf
import hub.http.plugins
import hub.registry.RegistryClient
import hub.registry.registryHttp
import hub.skipTwoStepSetup
import hub.sync.AMD64
import hub.sync.FakeRegistry
import hub.sync.INDEX
import hub.sync.SINGLE
import hub.sync.SyncService
import hub.testSigner
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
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
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

private const val HUB_ORIGIN = "https://hub.example.com"
private const val SIGN_KEY = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
private const val ENCRYPT_KEY = "000102030405060708090a0b0c0d0e0f"
private const val OWNERS =
    """
    UPDATE tags SET pushed_by = 'minh', pushed_at = '2026-11-12T03:00:00Z', pull_count = 3 WHERE repo = 'team/app' AND tag = '1.4.2';
    UPDATE tags SET pushed_by = 'thomas', pushed_at = '2026-11-12T04:00:00Z' WHERE repo = 'team/app' AND tag = 'latest';
    UPDATE repo_images SET pushed_by = 'minh', pushed_at = '2026-11-12T03:00:00Z', pull_count = 2 WHERE repo = 'team/app' AND digest = '$INDEX';
    """

class ImageTest {
    @TempDir
    lateinit var dir: Path

    private lateinit var database: Database

    private fun write(sql: String) = transaction(database) { (connection.connection as Connection).update(sql) }

    private fun hub(test: suspend ApplicationTestBuilder.() -> Unit) =
        testApplication {
            database = connect(dir.resolve("hub.db").toString())
            Migrations.apply(database)
            skipTwoStepSetup(database)
            val db = Db(database)
            val registry = RegistryClient(registryHttp(FakeRegistry().engine, "0.3.0"), "http://registry:5000", "hub-bot", testSigner)
            val clock = TestClock(Instant.parse("2026-11-12T02:00:00Z"))
            SyncService(db, registry, clock).run()
            write(OWNERS)
            val auth =
                AuthService(db, htpasswdOf(dir, "thomas", "minh", "alex"), setOf("thomas"), setOf("hub-bot"), "registry.example.com", clock)
            application {
                plugins(HUB_ORIGIN)
                authPlugins(SIGN_KEY, ENCRYPT_KEY, auth)
                routing {
                    authRoutes(auth)
                    imageRoutes(ImageService(db) { false })
                }
            }
            test()
        }

    private suspend fun HttpClient.signIn(username: String): String =
        post("/api/auth/login") {
            header(HttpHeaders.Origin, HUB_ORIGIN)
            header(HttpHeaders.XForwardedProto, "https")
            contentType(ContentType.Application.Json)
            setBody("""{"username":"$username","password":"right"}""")
        }.headers[HttpHeaders.SetCookie]!!.substringBefore(";")

    private suspend fun HttpClient.read(
        path: String,
        cookie: String,
    ): HttpResponse = get(path) { header(HttpHeaders.Cookie, cookie) }

    private suspend fun HttpClient.image(
        path: String,
        cookie: String,
    ): ImageDetail = Json.decodeFromString(read(path, cookie).bodyAsText())

    @Test
    fun `an image returns its platforms, config, layers, tags newest first and accepts a digest ref`() =
        hub {
            val thomas = client.signIn("thomas")
            val body = client.read("/api/images/team/app?ref=1.4.2", thomas).bodyAsText()
            contract("image", body)
            val image = Json.decodeFromString<ImageDetail>(body)
            assertEquals(INDEX, image.digest)
            assertEquals(listOf("latest", "1.4.2"), image.tags)
            assertEquals(1, image.attestations)
            assertEquals(
                "2026-11-12T03:00:00Z false minh 5 true",
                "${image.pushedAt} ${image.approximate} ${image.pushedBy} ${image.pullCount} ${image.canDeleteImage}",
            )
            assertEquals(2, image.platforms.size)
            val arm64 = image.platforms.last()
            assertEquals("linux arm64 v8", "${arm64.os} ${arm64.arch} ${arm64.variant}")
            assertEquals(3462301, arm64.sizeBytes)
            assertEquals("2026-10-25T08:12:44Z", arm64.config.created)
            assertEquals(listOf("/app/server"), arm64.config.entrypoint)
            assertEquals(listOf("--port", "8080"), arm64.config.cmd)
            assertEquals("app", arm64.config.user)
            assertEquals("/app", arm64.config.workingDir)
            assertEquals(listOf("8080/tcp"), arm64.config.ports)
            assertEquals(listOf("zstd", "zstd"), arm64.layers.map { it.compression })
            assertEquals(listOf("ADD alpine-minirootfs.tar.gz /", "COPY /build/app /app"), arm64.layers.map { it.command })
            assertEquals(body, client.read("/api/images/team/app?ref=$INDEX", thomas).bodyAsText())
        }

    @Test
    fun `a pre-hub single-platform image uses its earliest first-seen time and reads layer compression`() =
        hub {
            write(
                """
                UPDATE manifest_blobs SET media_type = 'application/vnd.oci.image.layer.v1.tar+gzip' WHERE manifest_digest = '$SINGLE' AND position = 1;
                UPDATE manifest_blobs SET media_type = 'application/vnd.oci.image.layer.v1.tar' WHERE manifest_digest = '$SINGLE' AND position = 2;
                INSERT INTO tags (repo, tag, digest, first_seen_at) VALUES ('team/tool', '0.8.0', '$SINGLE', '2026-11-11T01:00:00Z');
                """.trimIndent(),
            )
            val thomas = client.signIn("thomas")
            val image = Json.decodeFromString<ImageDetail>(client.read("/api/images/team/tool?ref=0.9.0", thomas).bodyAsText())
            assertEquals(0, image.attestations)
            assertEquals("2026-11-11T01:00:00Z true null", "${image.pushedAt} ${image.approximate} ${image.pushedBy}")
            assertEquals(listOf("0.9.0", "0.8.0"), image.tags)
            assertEquals(1, image.platforms.size)
            val platform = image.platforms.single()
            assertEquals("linux arm64 null $SINGLE", "${platform.os} ${platform.arch} ${platform.variant} ${platform.digest}")
            assertEquals(listOf("gzip", null), platform.layers.map { it.compression })
        }

    @Test
    fun `canDeleteImage follows ownership for owner, member and admin`() =
        hub {
            write(
                """
                UPDATE tags SET pushed_by = 'minh' WHERE repo = 'team/tool';
                UPDATE repo_images SET pushed_by = 'minh' WHERE repo = 'team/tool';
                """.trimIndent(),
            )
            val minh = client.signIn("minh")
            val alex = client.signIn("alex")
            val thomas = client.signIn("thomas")
            assertEquals(false, client.image("/api/images/team/app?ref=1.4.2", minh).canDeleteImage)
            assertEquals(true, client.image("/api/images/team/tool?ref=0.9.0", minh).canDeleteImage)
            assertEquals(false, client.image("/api/images/team/tool?ref=0.9.0", alex).canDeleteImage)
            assertEquals(true, client.image("/api/images/team/app?ref=1.4.2", thomas).canDeleteImage)
        }

    @Test
    fun `missing ref is bad request, and unknown repo, tag or untagged digest is not found`() =
        hub {
            val thomas = client.signIn("thomas")
            for (path in listOf("/api/images/team/app", "/api/images/team/app?ref=")) {
                val bad = client.read(path, thomas)
                assertEquals(HttpStatusCode.BadRequest, bad.status)
                assertEquals("""{"code":"bad_request","message":"Bad request"}""", bad.bodyAsText())
            }
            for (path in listOf(
                "/api/images/team/nothing?ref=1.0",
                "/api/images/team/app?ref=missing",
                "/api/images/team/app?ref=$SINGLE",
                "/api/images/team/app?ref=$AMD64",
            )) {
                val missing = client.read(path, thomas)
                assertEquals(HttpStatusCode.NotFound, missing.status)
                assertEquals("""{"code":"not_found","message":"Not found"}""", missing.bodyAsText())
            }
            assertEquals(HttpStatusCode.Unauthorized, client.get("/api/images/team/app?ref=1.4.2").status)
        }
}
