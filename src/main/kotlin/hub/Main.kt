package hub

import hub.auth.AuthService
import hub.auth.authPlugins
import hub.auth.authRoutes
import hub.db.Db
import hub.db.Migrations
import hub.db.connect
import hub.http.plugins
import hub.registry.RegistryClient
import hub.registry.registryHttp
import hub.system.SystemService
import hub.system.systemRoutes
import io.ktor.client.engine.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.routing.routing
import java.time.Clock

const val API_PORT = 8080

fun main() {
    val conf = Config.fromEnv(System.getenv())
    val db = connect(conf.dbPath)
    Migrations.apply(db)

    val version =
        Config::class.java
            .getResource("/version.txt")!!
            .readText()
            .trim()

    val registry =
        RegistryClient(
            registryHttp(CIO.create(), version),
            conf.registryUrl,
            conf.registryUser,
            conf.registryPassword,
        )

    val auth =
        AuthService(
            Db(db),
            registry,
            conf.hubAdmins,
            conf.registryPublicHost,
            Clock.systemUTC(),
        )

    val system = SystemService(registry)

    embeddedServer(Netty, port = API_PORT) {
        plugins(conf.hubOrigin)
        authPlugins(conf.sessionSignKey, conf.sessionEncryptKey, auth)
        routing {
            authRoutes(auth)
            systemRoutes(system)
        }
    }.start(wait = true)
}
