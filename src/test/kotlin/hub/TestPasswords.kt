package hub

import hub.accounts.Htpasswd
import java.nio.file.Path
import kotlin.io.path.writeText

const val RIGHT_HASH = $$"$2y$04$wlStfZNps303B.0Ao9OaAO.40BXEBRwj6P0nE3htDz0.6z/8oWjIq"

fun htpasswdOf(
    dir: Path,
    vararg users: String,
) = Htpasswd(dir.resolve("htpasswd").also { file -> file.writeText(users.joinToString("") { "$it:$RIGHT_HASH\n" }) })
