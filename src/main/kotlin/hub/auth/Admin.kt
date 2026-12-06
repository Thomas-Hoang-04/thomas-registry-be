package hub.auth

import hub.http.ApiException
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.principal

fun ApplicationCall.admin(): User =
    principal<User>()!!.takeIf { it.admin } ?: throw ApiException(HttpStatusCode.Forbidden, "not_admin", "Admins only")
