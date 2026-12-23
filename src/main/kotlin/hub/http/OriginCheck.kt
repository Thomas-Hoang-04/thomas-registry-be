package hub.http

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path

const val TOKEN_PATH = "/api/registry/token"

fun originCheck(hubOrigin: String) =
    createApplicationPlugin("OriginCheck") {
        onCall { call ->
            val request = call.request
            if (request.httpMethod != HttpMethod.Get && request.path() != TOKEN_PATH && request.headers[HttpHeaders.Origin] != hubOrigin) {
                throw ApiException(HttpStatusCode.Forbidden, "bad_origin", "Origin not allowed")
            }
        }
    }
