package hub.http

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.request.httpMethod

fun originCheck(hubOrigin: String) =
    createApplicationPlugin("OriginCheck") {
        onCall { call ->
            if (call.request.httpMethod != HttpMethod.Get && call.request.headers[HttpHeaders.Origin] != hubOrigin) {
                throw ApiException(HttpStatusCode.Forbidden, "bad_origin", "Origin not allowed")
            }
        }
    }
