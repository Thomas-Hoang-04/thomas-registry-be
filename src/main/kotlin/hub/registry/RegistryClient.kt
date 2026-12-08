package hub.registry

import hub.http.ApiException
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.basicAuth
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.Json
import java.io.IOException

private const val MAX_REQUESTS = 8
private const val PAGE_SIZE = 100
private val NEXT = Regex("""<([^>]+)>; rel="next"""")
private val json = Json { ignoreUnknownKeys = true }

class RegistryUnavailable : ApiException(HttpStatusCode.ServiceUnavailable, "registry_unavailable", "The registry is unavailable")

class RegistryClient(
    private val http: HttpClient,
    private val base: String,
    private val user: String,
    private val password: String,
) {
    private val gate = Semaphore(MAX_REQUESTS)

    suspend fun ping(): Boolean = send("/v2/").status == HttpStatusCode.OK

    suspend fun accepts(
        username: String,
        secret: String,
    ): Boolean = send("/v2/", username, secret).status == HttpStatusCode.OK

    suspend fun repositories(): List<String> = paged("/v2/_catalog?n=$PAGE_SIZE") { json.decodeFromString<Catalog>(it).repositories }

    suspend fun tags(repo: String): List<String> =
        paged("/v2/$repo/tags/list?n=$PAGE_SIZE") {
            json.decodeFromString<TagList>(it).tags.orEmpty()
        }

    suspend fun digestOf(
        repo: String,
        tag: String,
    ): String? =
        send("/v2/$repo/manifests/$tag") {
            method = HttpMethod.Head
            header(HttpHeaders.Accept, MediaTypes.MANIFESTS)
        }.takeIf { it.status == HttpStatusCode.OK }?.headers?.get("Docker-Content-Digest")

    suspend fun manifest(
        repo: String,
        digest: String,
    ): Manifest {
        val response = send("/v2/$repo/manifests/$digest") { header(HttpHeaders.Accept, MediaTypes.MANIFESTS) }
        return json.decodeFromString<Manifest>(response.bodyAsText()).copy(mediaType = response.headers[HttpHeaders.ContentType]!!)
    }

    suspend fun config(
        repo: String,
        digest: String,
    ): ImageConfig = json.decodeFromString(send("/v2/$repo/blobs/$digest").bodyAsText())

    suspend fun untag(
        repo: String,
        tag: String,
    ) = delete("/v2/$repo/manifests/$tag")

    suspend fun deleteManifest(
        repo: String,
        digest: String,
    ) = delete("/v2/$repo/manifests/$digest")

    private suspend fun delete(path: String) {
        val status = send(path) { method = HttpMethod.Delete }.status
        check(status == HttpStatusCode.Accepted) { "The registry answered $status to DELETE $path" }
    }

    private suspend fun paged(
        first: String,
        items: (String) -> List<String>,
    ): List<String> {
        val all = mutableListOf<String>()
        var path: String? = first
        while (path != null) {
            val response = send(path)
            check(response.status != HttpStatusCode.Unauthorized) { "The registry refused $user: check REGISTRY_PASSWORD" }
            all += items(response.bodyAsText())
            path = NEXT.find(response.headers[HttpHeaders.Link].orEmpty())?.groupValues?.get(1)
        }
        return all
    }

    private suspend fun send(
        path: String,
        username: String = user,
        secret: String = password,
        configure: HttpRequestBuilder.() -> Unit = {},
    ): HttpResponse =
        gate.withPermit {
            val response =
                try {
                    http.request("$base$path") {
                        basicAuth(username, secret)
                        configure()
                    }
                } catch (_: IOException) {
                    throw RegistryUnavailable()
                }
            if (response.status.value >= HttpStatusCode.InternalServerError.value) throw RegistryUnavailable()
            response
        }
}
