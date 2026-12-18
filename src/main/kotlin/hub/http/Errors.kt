package hub.http

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.application.log
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.ContentTransformationException
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException

@Serializable
data class ApiError(
    val code: String,
    val message: String,
)

@Serializable
data class TagsChangedError(
    val code: String,
    val message: String,
    val tags: List<String>,
)

@Serializable
data class RegistryErrors(
    val errors: List<ApiError>,
)

open class ApiException(
    val status: HttpStatusCode,
    val code: String,
    override val message: String,
) : Exception(message)

class TagsChanged(
    val tags: List<String>,
) : ApiException(HttpStatusCode.Conflict, "tags_changed", "The tags on this image changed")

class RegistryRefusal(
    val status: HttpStatusCode,
    val code: String,
    override val message: String,
) : Exception(message)

fun Application.errors() {
    install(StatusPages) {
        exception<ApiException> { call, e ->
            call.respond(e.status, ApiError(e.code, e.message))
        }
        exception<TagsChanged> { call, e ->
            call.respond(e.status, TagsChangedError(e.code, e.message, e.tags))
        }
        exception<RegistryRefusal> { call, e ->
            call.respond(e.status, RegistryErrors(listOf(ApiError(e.code, e.message))))
        }
        exception<BadRequestException> { call, _ ->
            call.respond(HttpStatusCode.BadRequest, ApiError("bad_request", "Bad request"))
        }
        exception<ContentTransformationException> { call, _ ->
            call.respond(HttpStatusCode.BadRequest, ApiError("bad_request", "Bad request"))
        }
        exception<SerializationException> { call, _ ->
            call.respond(HttpStatusCode.BadRequest, ApiError("bad_request", "Bad request"))
        }
        exception<Throwable> { call, e ->
            call.application.log.error("Unhandled error", e)
            call.respond(HttpStatusCode.InternalServerError, ApiError("internal", "Something went wrong"))
        }
        status(HttpStatusCode.NotFound) { call, _ ->
            call.respond(HttpStatusCode.NotFound, ApiError("not_found", "Not found"))
        }
        status(HttpStatusCode.TooManyRequests) { call, _ ->
            call.respond(HttpStatusCode.TooManyRequests, ApiError("rate_limited", "Too many requests"))
        }
    }
}
