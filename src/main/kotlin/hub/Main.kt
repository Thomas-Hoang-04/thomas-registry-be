package hub

import hub.db.Migrations
import hub.db.connect
import hub.http.plugins
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty

const val API_PORT = 8080

fun main() {
    val conf = Config.fromEnv(System.getenv())
    Migrations.apply(connect(conf.dbPath))
    embeddedServer(Netty, port = API_PORT) {
        plugins(conf.hubOrigin)
    }.start(wait = true)
}
