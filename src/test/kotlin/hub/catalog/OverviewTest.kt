@file:Suppress("SameParameterValue")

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
import hub.sync.ARM64
import hub.sync.FakeRegistry
import hub.sync.INDEX
import hub.sync.SINGLE
import hub.sync.SyncService
import hub.system.lastGc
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.time.Instant
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val HUB_ORIGIN = "https://hub.example.com"
private const val SIGN_KEY = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
private const val ENCRYPT_KEY = "000102030405060708090a0b0c0d0e0f"
private const val OWNERS =
    """
    UPDATE tags SET pushed_by = 'minh', pushed_at = '2026-11-12T03:00:00Z' WHERE repo = 'team/app' AND tag = '1.4.2';
    UPDATE tags SET pushed_by = 'thomas', pushed_at = '2026-11-12T04:00:00Z' WHERE repo = 'team/app' AND tag = 'latest';
    UPDATE repo_images SET pushed_by = 'minh', pushed_at = '2026-11-12T03:00:00Z' WHERE repo = 'team/app' AND digest = '$INDEX';
    """
private const val LAST_RUN =
    """{"finishedAt":"2026-11-01T03:07:12+07:00","dryRun":0,"result":"ok",""" +
        """"summary":"1203 blobs marked, 17 blobs and 2 manifests eligible for deletion","usedAfter":"1.6G","nextRun":"2026-12-06T03:07:00+07:00"}"""
private const val FOUND =
    """
    INSERT INTO scan_findings (digest, vuln_id, pkg_name, installed, pkg_path, severity) VALUES
        ('$AMD64', 'CVE-1', 'semver', '7.3.7', 'app/package.json', 'high'),
        ('$AMD64', 'CVE-1', 'semver', '7.3.7', 'npm/package.json', 'high'),
        ('$ARM64', 'CVE-2', 'openssl', '3.0.1', '', 'critical'),
        ('$SINGLE', 'CVE-3', 'openssl', '3.0.1', '', 'medium');
    """

@Suppress("SameParameterValue")
class OverviewTest {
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
            val sync = SyncService(db, registry, clock)
            sync.run()
            write(OWNERS)
            val auth = AuthService(db, htpasswdOf(dir, "thomas"), setOf("thomas"), setOf("hub-bot"), "registry.example.com", clock)
            val gcDir = dir.resolve("gc").createDirectories()
            gcDir.resolve("last-run.json").writeText(LAST_RUN)
            application {
                plugins(HUB_ORIGIN)
                authPlugins(SIGN_KEY, ENCRYPT_KEY, auth)
                routing {
                    authRoutes(auth)
                    overviewRoutes(OverviewService(db, dir, sync::lastSyncAt, sync::stale) { lastGc(gcDir) })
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

    @Test
    fun `overview returns counts, disk space, recent pushes, repo sizes, the last sweep and the image with serious issues`() =
        hub {
            write(FOUND)
            val thomas = client.signIn("thomas")
            val body = client.read("/api/overview", thomas).bodyAsText()
            contract("overview", body)
            val overview = Json.decodeFromString<Overview>(body)
            val store =
                withContext(Dispatchers.IO) {
                    Files.getFileStore(dir)
                }
            assertEquals("2 4 2 17311505", "${overview.repositories} ${overview.tags} ${overview.images} ${overview.storedBytes}")
            assertEquals(store.totalSpace, overview.diskTotalBytes)
            assertTrue(overview.diskFreeBytes in 1..overview.diskTotalBytes)
            assertEquals(GcStatus("2026-11-01T03:07:12+07:00", false, "ok", 17, "2026-12-06T03:07:00+07:00"), overview.gc)
            assertEquals(listOf(Attention("team/app", "latest", INDEX, 1, 0)), overview.needsAttention)
            assertEquals("2026-11-12T02:00:00Z false", "${overview.lastSyncAt} ${overview.stale}")
            assertEquals(
                listOf(RecentPush("team/app", "1.4.2", INDEX, "minh", "2026-11-12T03:00:00Z", true)),
                overview.recentPushes,
            )
            assertEquals(
                listOf(RepoSize("team/app", 13849204), RepoSize("team/tool", 3462301)),
                overview.repoSizes,
            )
            assertEquals(HttpStatusCode.Unauthorized, client.get("/api/overview").status)
        }

    @Test
    fun `storedBytes counts a shared blob once across repositories`() =
        hub {
            write(
                """
                INSERT INTO images (digest, media_type, kind, os, arch) VALUES ('sha256:7777', 'application/vnd.oci.image.manifest.v1+json', 'image', 'linux', 'amd64');
                INSERT INTO manifest_blobs (manifest_digest, position, blob_digest, role, media_type, size_bytes) VALUES
                    ('sha256:7777', 0, 'sha256:single-base', 'layer', 'application/vnd.oci.image.layer.v1.tar+zstd', 3408729),
                    ('sha256:7777', 1, 'sha256:extra-blob', 'layer', 'application/vnd.oci.image.layer.v1.tar+zstd', 1000);
                INSERT INTO tags (repo, tag, digest, first_seen_at) VALUES ('team/clone', '1.0', 'sha256:7777', '2026-11-12T02:00:00Z');
                """.trimIndent(),
            )
            val overview = Json.decodeFromString<Overview>(client.read("/api/overview", client.signIn("thomas")).bodyAsText())
            assertEquals(17312505, overview.storedBytes)
            assertEquals(3409729, overview.repoSizes.first { it.name == "team/clone" }.sizeBytes)
            assertEquals(3462301, overview.repoSizes.first { it.name == "team/tool" }.sizeBytes)
        }

    @Test
    fun `recentPushes limits to 10 newest image pushes, omits redundant latest, and repoSizes limits to 10 largest`() =
        hub {
            write(
                """
                UPDATE tags SET pushed_by = 'thomas', pushed_at = '2026-11-12T05:00:00Z' WHERE repo = 'team/app' AND tag = 'sha256-1111.sig';
                UPDATE tags SET pushed_by = 'minh', pushed_at = '2026-11-12T06:00:00Z' WHERE repo = 'team/tool' AND tag = '0.9.0';
                INSERT INTO tags (repo, tag, digest, first_seen_at, pushed_at, pushed_by)
                VALUES ('team/tool', 'latest', '$SINGLE', '2026-11-12T02:00:00Z', '2026-11-12T07:00:00Z', 'thomas');
                """.trimIndent(),
            )
            for (i in 1..10) {
                val ts = "2026-11-12T${(10 + i).toString().padStart(2, '0')}:00:00Z"
                val digest = "sha256:repo$i"
                val size = i * 1000L
                val pushed = if (i <= 8) "'$ts', 'thomas'" else "NULL, NULL"
                write(
                    """
                    INSERT INTO images (digest, media_type, kind, os, arch)
                    VALUES ('$digest', 'application/vnd.oci.image.manifest.v1+json', 'image', 'linux', 'amd64');
                    INSERT INTO manifest_blobs (manifest_digest, position, blob_digest, role, media_type, size_bytes)
                    VALUES ('$digest', 0, 'sha256:blob$i', 'layer', 'application/vnd.oci.image.layer.v1.tar+zstd', $size);
                    INSERT INTO tags (repo, tag, digest, first_seen_at, pushed_at, pushed_by)
                    VALUES ('team/extra$i', 'latest', '$digest', '$ts', $pushed);
                    """.trimIndent(),
                )
            }
            val overview = Json.decodeFromString<Overview>(client.read("/api/overview", client.signIn("thomas")).bodyAsText())
            assertEquals(10, overview.recentPushes.size)
            val first = overview.recentPushes.first()
            assertEquals("team/extra8:latest false", "${first.repo}:${first.tag} ${first.alsoLatest}")
            assertEquals(
                listOf("team/tool:0.9.0 true", "team/app:1.4.2 true"),
                overview.recentPushes.takeLast(2).map { "${it.repo}:${it.tag} ${it.alsoLatest}" },
            )
            assertEquals(10, overview.repoSizes.size)
            assertEquals("team/app", overview.repoSizes.first().name)
            assertEquals("team/extra3", overview.repoSizes.last().name)
        }
}
