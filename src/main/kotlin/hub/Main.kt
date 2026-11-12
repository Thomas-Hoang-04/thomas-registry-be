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
import hub.sync.SyncService
import hub.system.SystemService
import hub.system.systemRoutes
import io.ktor.client.engine.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.routing.routing
import java.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

const val API_PORT = 8080
private val SYNC_EVERY = 15.minutes
private val PRUNE_EVERY = 1.hours

fun main() {
    val conf = Config.fromEnv(System.getenv())
    val dbConn = connect(conf.dbPath)
    Migrations.apply(dbConn)

    val version =
        Config::class.java
            .getResource("/version.txt")!!
            .readText()
            .trim()

    val db = Db(dbConn)
    val clock = Clock.systemUTC()

    val registry =
        RegistryClient(
            registryHttp(CIO.create(), version),
            conf.registryUrl,
            conf.registryUser,
            conf.registryPassword,
        )

    val auth =
        AuthService(
            db,
            registry,
            conf.hubAdmins,
            conf.registryPublicHost,
            Clock.systemUTC(),
        )

    val sync = SyncService(db, registry, clock)

    val system = SystemService(registry, sync::lastSyncAt)

    val worker = workerScope()
    worker.every(SYNC_EVERY) { sync.run() }
    worker.every(PRUNE_EVERY) { auth.prune() }

    embeddedServer(Netty, port = API_PORT) {
        plugins(conf.hubOrigin)
        authPlugins(conf.sessionSignKey, conf.sessionEncryptKey, auth)
        routing {
            authRoutes(auth)
            systemRoutes(system)
        }
    }.start(wait = true)
}
