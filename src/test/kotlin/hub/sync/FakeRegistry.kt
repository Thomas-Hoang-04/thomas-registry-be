package hub.sync

import hub.registry.Catalog
import hub.registry.MediaTypes
import hub.registry.TagList
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.serialization.json.Json

const val INDEX = "sha256:1111"
const val AMD64 = "sha256:2222"
const val ARM64 = "sha256:3333"
const val ATTESTATION = "sha256:4444"
const val SIGNATURE = "sha256:5555"
const val SINGLE = "sha256:6666"
private const val CONFIG = "application/vnd.oci.image.config.v1+json"
private const val ZSTD = "application/vnd.oci.image.layer.v1.tar+zstd"

private fun manifest(
    name: String,
    layerType: String = ZSTD,
) = """{"schemaVersion":2,"mediaType":"${MediaTypes.OCI_MANIFEST}",
    "config":{"mediaType":"$CONFIG","digest":"sha256:$name-config","size":1472},
    "layers":[{"mediaType":"$layerType","digest":"sha256:$name-base","size":3408729},
        {"mediaType":"$layerType","digest":"sha256:$name-app","size":52100}]}"""

private fun platform(
    digest: String,
    platform: String,
    annotations: String = "{}",
) = """{"mediaType":"${MediaTypes.OCI_MANIFEST}","digest":"$digest","size":480,"platform":$platform,"annotations":$annotations}"""

private val index =
    """{"schemaVersion":2,"mediaType":"${MediaTypes.OCI_INDEX}","manifests":[
    ${platform(AMD64, """{"architecture":"amd64","os":"linux"}""")},
    ${platform(ARM64, """{"architecture":"arm64","os":"linux","variant":"v8"}""")},
    ${platform(
        ATTESTATION,
        """{"architecture":"unknown","os":"unknown"}""",
        """{"vnd.docker.reference.type":"attestation-manifest"}""",
    )}]}"""

private const val IMAGE_CONFIG =
    """{"architecture":"arm64","os":"linux","created":"2026-10-25T08:12:44.123456789Z",
    "config":{"User":"app","WorkingDir":"/app","Entrypoint":["/app/server"],"Cmd":["--port","8080"],
        "ExposedPorts":{"8080/tcp":{}},"Env":["PATH=/usr/local/bin:/usr/bin","APP_HOME=/app"],
        "Labels":{"org.opencontainers.image.source":"https://github.com/thomas/app"}},
    "history":[
    {"created_by":"ADD alpine-minirootfs.tar.gz /"},
    {"created_by":"ENV APP_HOME=/app","empty_layer":true},
    {"created_by":"COPY /build/app /app"}]}"""

class FakeRegistry {
    val tags =
        mutableMapOf(
            "team/app" to mutableMapOf("1.4.2" to INDEX, "latest" to INDEX, "sha256-1111.sig" to SIGNATURE),
            "team/tool" to mutableMapOf("0.9.0" to SINGLE),
        )
    val fetched = mutableListOf<String>()
    var up = true

    private val manifests =
        mapOf(
            INDEX to index,
            AMD64 to manifest("amd64"),
            ARM64 to manifest("arm64"),
            ATTESTATION to manifest("attestation", "application/vnd.in-toto+json"),
            SIGNATURE to manifest("signature", "application/vnd.dev.cosign.simplesigning.v1+json"),
            SINGLE to manifest("single"),
        )

    val engine =
        MockEngine { request ->
            val path = request.url.encodedPath.removePrefix("/v2/")
            val repo = path.substringBefore("/tags/").substringBefore("/manifests/")
            val name = path.substringAfterLast("/")
            when {
                !up -> {
                    respond("", HttpStatusCode.BadGateway)
                }

                path == "_catalog" -> {
                    respond(Json.encodeToString(Catalog(tags.keys.toList())))
                }

                path.endsWith("/tags/list") -> {
                    respond(Json.encodeToString(TagList(tags[repo]?.keys?.toList())))
                }

                request.method == HttpMethod.Head -> {
                    when (val digest = tags[repo]?.get(name)) {
                        null -> respond("", HttpStatusCode.NotFound)
                        else -> respond("", headers = headersOf("Docker-Content-Digest", digest))
                    }
                }

                request.method == HttpMethod.Delete -> {
                    val repoTags = tags.getValue(repo)
                    val removed = repoTags.keys.removeAll(repoTags.filterValues { it == name }.keys + name)
                    respond("", if (removed) HttpStatusCode.Accepted else HttpStatusCode.NotFound)
                }

                else -> {
                    fetched += name
                    val type = if (name == INDEX) MediaTypes.OCI_INDEX else MediaTypes.OCI_MANIFEST
                    when (val body = manifests[name]) {
                        null -> respond(IMAGE_CONFIG)
                        else -> respond(body, headers = headersOf(HttpHeaders.ContentType, type))
                    }
                }
            }
        }
}
