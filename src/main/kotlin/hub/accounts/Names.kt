package hub.accounts

import hub.db.SystemAccounts
import hub.http.ApiException
import io.ktor.http.HttpStatusCode
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll

private val USERNAME = Regex("[a-z0-9_-]{3,32}")

fun requireUsername(username: String) {
    if (!USERNAME.matches(username)) {
        throw ApiException(HttpStatusCode.BadRequest, "invalid_username", "Use 3–32 lowercase letters, digits, - or _")
    }
}

fun usernameTaken() = ApiException(HttpStatusCode.Conflict, "username_taken", "That username is taken")

fun isSystemAccount(username: String) = SystemAccounts.selectAll().where { SystemAccounts.username eq username }.any()
