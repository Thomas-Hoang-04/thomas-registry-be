package hub

import hub.events.DOCKER_AGENT
import hub.registry.MediaTypes
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.UserAgent
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.head
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import java.security.MessageDigest

private const val LAYER = "application/vnd.oci.image.layer.v1.tar+gzip"
private const val CONFIG = "application/vnd.oci.image.config.v1+json"
private const val IN_TOTO = "application/vnd.in-toto+json"

class LiveClient(
    private val base: String,
) {
    private val http = HttpClient(CIO) { install(UserAgent) { agent = DOCKER_AGENT } }
    private lateinit var index: String
    lateinit var token: String

    private fun HttpRequestBuilder.thomas() = bearerAuth(token)

    private fun digest(bytes: ByteArray) = "sha256:" + MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()

    private suspend fun blob(
        repo: String,
        content: String,
    ): String {
        val bytes = content.toByteArray()
        val digest = digest(bytes)
        val upload = http.post("$base/v2/$repo/blobs/uploads/") { thomas() }.headers[HttpHeaders.Location]!!
        http.put("$upload&digest=$digest") {
            thomas()
            setBody(bytes)
        }
        return """{"mediaType":"%s","digest":"$digest","size":${bytes.size}}"""
    }

    suspend fun manifest(
        repo: String,
        ref: String,
        body: String,
    ): String {
        http.put("$base/v2/$repo/manifests/$ref") {
            thomas()
            contentType(ContentType.parse(body.substringAfter("\"mediaType\":\"").substringBefore('"')))
            setBody(body)
        }
        return digest(body.toByteArray())
    }

    private suspend fun platform(
        repo: String,
        arch: String,
    ): String {
        val config =
            """{"architecture":"$arch","os":"linux","created":"2026-11-14T08:00:00Z",""" +
                """"config":{"Entrypoint":["/app/server"],"ExposedPorts":{"8080/tcp":{}}},"history":[{"created_by":"COPY app /app"}]}"""
        return """{"schemaVersion":2,"mediaType":"${MediaTypes.OCI_MANIFEST}","config":${blob(repo, config).format(CONFIG)},""" +
            """"layers":[${blob(repo, "layer for $arch").format(LAYER)}]}"""
    }

    private suspend fun untagged(
        repo: String,
        body: String,
        platform: String,
        annotations: String = "{}",
    ): String {
        val digest = manifest(repo, digest(body.toByteArray()), body)
        return """{"mediaType":"${MediaTypes.OCI_MANIFEST}","digest":"$digest","size":${body.length},""" +
            """"platform":$platform,"annotations":$annotations}"""
    }

    suspend fun push(
        repo: String,
        tag: String,
    ): String {
        val amd64 = untagged(repo, platform(repo, "amd64"), """{"architecture":"amd64","os":"linux"}""")
        val arm64 = untagged(repo, platform(repo, "arm64"), """{"architecture":"arm64","os":"linux"}""")
        val provenance =
            """{"schemaVersion":2,"mediaType":"${MediaTypes.OCI_MANIFEST}","config":${blob(repo, "{}").format(CONFIG)},""" +
                """"layers":[${blob(repo, """{"_type":"https://in-toto.io/Statement/v0.1"}""").format(IN_TOTO)}]}"""
        val attestation =
            untagged(
                repo,
                provenance,
                """{"architecture":"unknown","os":"unknown"}""",
                """{"vnd.docker.reference.type":"attestation-manifest"}""",
            )
        index = """{"schemaVersion":2,"mediaType":"${MediaTypes.OCI_INDEX}","manifests":[$amd64,$arm64,$attestation]}"""
        return manifest(repo, tag, index)
    }

    suspend fun tag(
        repo: String,
        tag: String,
    ) = manifest(repo, tag, index)

    suspend fun pull(
        repo: String,
        tag: String,
        index: String,
        platform: String,
    ) {
        http.head("$base/v2/$repo/manifests/$tag") {
            thomas()
            header(HttpHeaders.Accept, MediaTypes.MANIFESTS)
        }
        http.get("$base/v2/$repo/manifests/$index") {
            thomas()
            header(HttpHeaders.Accept, MediaTypes.MANIFESTS)
        }
        http.get("$base/v2/$repo/manifests/$platform") {
            thomas()
            header(HttpHeaders.Accept, MediaTypes.MANIFESTS)
        }
    }

    suspend fun untag(
        repo: String,
        tag: String,
    ) {
        http.delete("$base/v2/$repo/manifests/$tag") { thomas() }
    }
}
