package hub.registry

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

private const val DIGEST = "sha256:3f2a9c1e"
private const val INDEX =
    """{"schemaVersion":2,"manifests":[
        {"mediaType":"application/vnd.oci.image.manifest.v1+json","digest":"sha256:aaaa","size":480,"platform":{"architecture":"amd64","os":"linux"}},
        {"mediaType":"application/vnd.oci.image.manifest.v1+json","digest":"sha256:bbbb","size":480,"platform":{"architecture":"arm64","os":"linux","variant":"v8"}}]}"""
private const val SINGLE =
    """{"schemaVersion":2,"mediaType":"application/vnd.docker.distribution.manifest.v2+json",
        "config":{"mediaType":"application/vnd.docker.container.image.v1+json","digest":"sha256:cccc","size":1472},
        "layers":[{"mediaType":"application/vnd.docker.image.rootfs.diff.tar.gzip","digest":"sha256:dddd","size":3408729}]}"""

private fun client(handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData) =
    RegistryClient(registryHttp(MockEngine(handler), "0.2.0"), "http://registry:5000", "hub-bot", "bot-password")

class RegistryClientTest {
    @Test
    fun `follows the Link header to the last page`() =
        runTest {
            val next = headersOf(HttpHeaders.Link, """</v2/_catalog?last=b&n=100>; rel="next"""")
            val registry =
                client { request ->
                    when (request.url.parameters["last"]) {
                        null -> respond("""{"repositories":["a","b"]}""", headers = next)
                        else -> respond("""{"repositories":["team/c"]}""")
                    }
                }
            assertEquals(listOf("a", "b", "team/c"), registry.repositories())
        }

    @Test
    fun `a repository with no tags has an empty list`() =
        runTest {
            val registry = client { respond("""{"name":"team/app","tags":null}""") }
            assertEquals(emptyList(), registry.tags("team/app"))
        }

    @Test
    fun `sends hub-bot's credentials, the user agent and all four manifest types`() =
        runTest {
            val registry =
                client { request ->
                    assertEquals(HttpMethod.Head, request.method)
                    assertEquals(listOf("Basic aHViLWJvdDpib3QtcGFzc3dvcmQ="), request.headers.getAll(HttpHeaders.Authorization))
                    assertEquals("thomas-hub/0.2.0", request.headers[HttpHeaders.UserAgent])
                    assertEquals(MediaTypes.MANIFESTS, request.headers[HttpHeaders.Accept])
                    respond("", headers = headersOf("Docker-Content-Digest", DIGEST))
                }
            assertEquals(DIGEST, registry.digestOf("team/app", "1.4.2"))
        }

    @Test
    fun `an unknown tag has no digest`() =
        runTest {
            val registry = client { respond("", HttpStatusCode.NotFound) }
            assertNull(registry.digestOf("team/app", "nope"))
        }

    @Test
    fun `tells an index from a single manifest by its content type`() =
        runTest {
            val registry =
                client { request ->
                    when (request.url.encodedPath.substringAfterLast("/")) {
                        "sha256:1111" -> respond(INDEX, headers = headersOf(HttpHeaders.ContentType, MediaTypes.OCI_INDEX))
                        else -> respond(SINGLE, headers = headersOf(HttpHeaders.ContentType, MediaTypes.DOCKER_MANIFEST))
                    }
                }
            val index = registry.manifest("team/app", "sha256:1111")
            assertEquals(true, index.isIndex)
            assertEquals(listOf("amd64", "arm64"), index.manifests.map { it.platform!!.architecture })
            val single = registry.manifest("team/app", "sha256:2222")
            assertEquals(false, single.isIndex)
            assertEquals("sha256:cccc", single.config!!.digest)
            assertEquals(listOf(3408729L), single.layers.map { it.size })
        }

    @Test
    fun `checks a user's own credentials`() =
        runTest {
            val registry =
                client { request ->
                    when (request.headers.getAll(HttpHeaders.Authorization)) {
                        listOf("Basic dGhvbWFzOnJpZ2h0") -> respond("{}")
                        listOf("Basic aHViLWJvdDpib3QtcGFzc3dvcmQ=") -> respond("{}")
                        else -> respond("", HttpStatusCode.Unauthorized)
                    }
                }
            assertEquals(true, registry.accepts("thomas", "right"))
            assertEquals(false, registry.accepts("thomas", "wrong"))
            assertEquals(true, registry.ping())
        }

    @Test
    fun `a 502 or a failed connection means the registry is unavailable`() =
        runTest {
            assertFailsWith<RegistryUnavailable> { client { respond("", HttpStatusCode.BadGateway) }.digestOf("team/app", "1.4.2") }
            assertFailsWith<RegistryUnavailable> { client { throw IOException("Connection refused") }.repositories() }
        }

    @Test
    fun `reads a config blob's created time and build commands`() =
        runTest {
            val registry =
                client { request ->
                    assertEquals("/v2/team/app/blobs/sha256:cccc", request.url.encodedPath)
                    respond(
                        """{"created":"2026-10-25T08:12:44Z","config":{"Env":["A=1"]},"history":[
                            {"created_by":"ADD rootfs.tar /"},{"created_by":"ENV A=1","empty_layer":true}]}""",
                    )
                }
            val config = registry.config("team/app", "sha256:cccc")
            assertEquals("2026-10-25T08:12:44Z", config.created)
            assertEquals(listOf<String?>("ADD rootfs.tar /"), config.commands(1))
            assertEquals(emptyList(), config.commands(2))
        }

    @Test
    fun `a refused hub-bot password is named`() =
        runTest {
            val registry = client { respond("""{"errors":[{"code":"UNAUTHORIZED"}]}""", HttpStatusCode.Unauthorized) }
            val error = assertFailsWith<IllegalStateException> { registry.repositories() }
            assertEquals("The registry refused hub-bot: check REGISTRY_PASSWORD", error.message)
        }
}
