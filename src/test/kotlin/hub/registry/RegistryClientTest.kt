package hub.registry

import hub.testSigner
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.util.Base64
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

private const val PULL = """hub-bot [{"type":"repository","name":"team/app","actions":["pull"]}]"""
private const val CATALOG = """hub-bot [{"type":"registry","name":"catalog","actions":["*"]}]"""
private const val DELETE = """hub-bot [{"type":"repository","name":"team/app","actions":["delete"]}]"""

private fun client(handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData) =
    RegistryClient(registryHttp(MockEngine(handler), "0.2.0"), "http://registry:5000", "hub-bot", testSigner)

private fun access(request: HttpRequestData): String {
    val token = request.headers[HttpHeaders.Authorization]!!.removePrefix("Bearer ")
    val claims = Json.parseToJsonElement(String(Base64.getUrlDecoder().decode(token.split(".")[1]))).jsonObject
    return "${claims.getValue("sub").jsonPrimitive.content} ${claims.getValue("access")}"
}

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
    fun `sends a hub-bot pull token, the user agent and all four manifest types`() =
        runTest {
            val registry =
                client { request ->
                    assertEquals(HttpMethod.Head, request.method)
                    assertEquals(PULL, access(request))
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
    fun `asks for the catalog, a delete and the ping each with its own token`() =
        runTest {
            val asked = mutableListOf<String>()
            val registry =
                client { request ->
                    asked += access(request)
                    respond("""{"repositories":[]}""", HttpStatusCode.Accepted)
                }
            registry.repositories()
            registry.untag("team/app", "old")
            registry.ping()
            assertEquals(listOf(CATALOG, DELETE, "hub-bot []"), asked)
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
    fun `a refused hub-bot token means the registry is unavailable, and is named`() =
        runTest {
            val registry = client { respond("""{"errors":[{"code":"UNAUTHORIZED"}]}""", HttpStatusCode.Unauthorized) }
            val error = assertFailsWith<RegistryUnavailable> { registry.repositories() }
            assertEquals("the registry doesn't trust hub-api's token: check auth/token.pem", error.reason)
            assertFailsWith<RegistryUnavailable> { registry.digestOf("team/app", "1.4.2") }
            assertFailsWith<RegistryUnavailable> { registry.untag("team/app", "1.4.2") }
        }
}
