package hub

import hub.accounts.AccountsService
import hub.accounts.Htpasswd
import hub.accounts.SystemAccountsService
import hub.accounts.accountRoutes
import hub.accounts.systemAccountRoutes
import hub.auth.AuthService
import hub.auth.MfaService
import hub.auth.PasskeyCredentials
import hub.auth.PasskeyService
import hub.auth.PasswordService
import hub.auth.Sealer
import hub.auth.SecondStep
import hub.auth.authPlugins
import hub.auth.authRoutes
import hub.auth.mfaRoutes
import hub.auth.passkeyRoutes
import hub.auth.passwordRoutes
import hub.auth.relyingParty
import hub.auth.secondStepRoutes
import hub.catalog.CatalogService
import hub.catalog.ImageService
import hub.catalog.OverviewService
import hub.catalog.catalogRoutes
import hub.catalog.imageRoutes
import hub.catalog.overviewRoutes
import hub.db.Db
import hub.db.Migrations
import hub.db.connect
import hub.deletion.DeletionService
import hub.deletion.deletionRoutes
import hub.events.ActivityPrune
import hub.events.ActivityService
import hub.events.BotRules
import hub.events.EventService
import hub.events.PullCounter
import hub.events.activityRoutes
import hub.events.eventPlugins
import hub.events.eventRoutes
import hub.http.h2cConnector
import hub.http.plugins
import hub.readme.ReadmeService
import hub.readme.readmeRoutes
import hub.registry.RegistryClient
import hub.registry.hubAgent
import hub.registry.registryHttp
import hub.retention.RetentionRunner
import hub.retention.RetentionService
import hub.retention.retentionRoutes
import hub.retention.retentionRunRoutes
import hub.scanning.ScanQueue
import hub.scanning.ScanService
import hub.scanning.ScanWorker
import hub.scanning.TrivyClient
import hub.scanning.TrivyServer
import hub.scanning.scanRoutes
import hub.scanning.trivyVersion
import hub.sync.IndexQueue
import hub.sync.SyncService
import hub.system.ManualSync
import hub.system.SystemService
import hub.system.lastGc
import hub.system.syncRoutes
import hub.system.systemRoutes
import hub.tokens.AccessTokenService
import hub.tokens.TokenService
import hub.tokens.TokenSigner
import hub.tokens.accessTokenRoutes
import hub.tokens.tokenRoutes
import io.ktor.client.engine.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.routing.routing
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import java.net.URI
import java.time.Clock
import java.time.LocalTime
import kotlin.io.path.Path
import kotlin.io.path.readText
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

const val API_PORT = 8080
const val EVENTS_PORT = 8081
private val SYNC_EVERY = 15.minutes
private val PRUNE_EVERY = 1.hours
private val NIGHTLY = LocalTime.of(2, 30)
private val SCAN = LocalTime.of(4, 0)
private val SCAN_EVERY = 30.seconds

fun main() {
    val conf = Config.fromEnv(System.getenv())
    val dbConn = connect(conf.dbPath)
    val dataDir = Path(conf.dbPath).toAbsolutePath().parent
    Migrations.apply(dbConn)

    val version =
        Config::class.java
            .getResource("/version.txt")!!
            .readText()
            .trim()

    val db = Db(dbConn)
    val clock = Clock.systemUTC()

    val signer =
        TokenSigner(
            Path(conf.tokenKeyPath).readText(),
            Path(conf.tokenCertPath).readText(),
            conf.registryPublicHost,
            clock,
        )
    val registry =
        RegistryClient(
            registryHttp(CIO.create(), version),
            conf.registryUrl,
            conf.registryUser,
            signer,
        )
    val htpasswd = Htpasswd(Path(conf.htpasswdPath))

    val auth =
        AuthService(
            db,
            htpasswd,
            conf.hubAdmins,
            setOf(conf.registryUser),
            conf.registryPublicHost,
            Clock.systemUTC(),
        )

    val sync = SyncService(db, registry, clock)

    val system = SystemService(registry) { db.read { sync.lastSyncAt() } }

    val catalog = CatalogService(db, sync::stale)

    val deletion = DeletionService(db, registry, clock, SharedLock(dataDir.resolve("deletions.lock")))

    val activity = ActivityService(db)

    val readme = ReadmeService(db, clock)

    val images = ImageService(db, sync::stale)
    val overview =
        OverviewService(
            db,
            Path(conf.registryDataDir),
            sync::lastSyncAt,
            sync::stale,
        ) { lastGc(Path(conf.gcStateDir)) }

    val scanQueue = ScanQueue(db, clock, conf.zone, SCAN)
    val trivyServer = TrivyServer(CIO.create(), conf.trivyServer)
    val trivy =
        TrivyClient(
            trivyServer,
            conf.trivyServer,
            conf.trivyToken,
            conf.registryUrl,
            conf.registryUser,
            signer,
        )
    val scanWorker = ScanWorker(scanQueue, trivyServer::status, trivy::check)
    val scans = ScanService(db, scanQueue, trivyServer::status)

    val retention = RetentionService(db, clock)
    val retentionRunner = RetentionRunner(db, registry, retention, clock, deletion.guard)
    val activityPrune = ActivityPrune(db, clock)

    val accs = AccountsService(db, htpasswd, conf.hubAdmins, conf.registryUser, clock)
    val systemAccs = SystemAccountsService(db, htpasswd, conf.registryUser, clock)
    val pwds = PasswordService(db, htpasswd, clock)
    val passkeys =
        PasskeyService(
            db,
            relyingParty(conf.hubOrigin, PasskeyCredentials(db)),
            htpasswd,
            auth,
            clock,
        )

    val sealer = Sealer(conf.mfaEncryptKey.hexToByteArray())
    val mfa = MfaService(db, sealer, clock)
    val mfaCf = SecondStep(db, sealer, auth, passkeys, clock)

    val tokens =
        TokenService(
            db,
            htpasswd,
            signer,
            setOf(conf.registryUser),
            URI(conf.hubOrigin).host,
            clock,
        )
    val accessTokens = AccessTokenService(db, clock)

    val workers = workerScope()
    val indexLock = SharedLock(dataDir.resolve("index.lock"))
    val queue =
        IndexQueue(workers) { repo ->
            indexLock.withLock {
                sync.repo(repo)
                scanQueue.addNew()
            }
        }
    val fullSync =
        suspend {
            indexLock.withLock {
                sync.run()
                scanQueue.addNew()
            }
        }
    val cleanup = suspend { indexLock.withLock(retentionRunner::run) }
    val rules =
        BotRules(
            conf.backendSubnet,
            hubAgent(version),
            "trivy/${trivyVersion()}",
        )
    val events =
        EventService(
            db,
            conf.registryUser,
            rules,
            PullCounter(db),
            queue,
        )

    val eventServer =
        embeddedServer(Netty, EVENTS_PORT) {
            eventPlugins(conf.eventsToken)
            routing { eventRoutes(queue, events) }
        }
    workers.every(PRUNE_EVERY) {
        auth.prune()
        passkeys.prune()
        tokens.prune()
    }
    val manualSync = ManualSync(db, clock) { queue.add(fullSync) }
    workers.launch {
        lead(SharedLock(dataDir.resolve("leader.lock"))) {
            eventServer.start()
            coroutineContext.job.invokeOnCompletion { eventServer.stop() }
            every(SYNC_EVERY) { queue.add(fullSync) }
            nightly(NIGHTLY, conf.zone, clock) { queue.add(cleanup) }
            nightly(NIGHTLY, conf.zone, clock) { activityPrune.run() }
            nightly(SCAN, conf.zone, clock) { scanQueue.addNight() }
            var recovered = false
            every(SCAN_EVERY) {
                if (!recovered) {
                    scanQueue.resume()
                    scanQueue.addMissed()
                    recovered = true
                }
                scanWorker.run()
            }
        }
    }

    embeddedServer(Netty, configure = { h2cConnector(API_PORT) }) {
        plugins(conf.hubOrigin)
        authPlugins(conf.sessionSignKey, conf.sessionEncryptKey, auth)
        routing {
            authRoutes(auth)
            accountRoutes(accs)
            systemAccountRoutes(systemAccs)

            passwordRoutes(pwds)
            mfaRoutes(mfa)
            passkeyRoutes(passkeys)
            secondStepRoutes(mfaCf)

            tokenRoutes(tokens)
            accessTokenRoutes(accessTokens)

            systemRoutes(system)
            catalogRoutes(catalog)
            imageRoutes(images)
            overviewRoutes(overview)
            readmeRoutes(readme)
            retentionRoutes(retention)
            retentionRunRoutes { queue.add(cleanup) }
            activityRoutes(activity)

            syncRoutes(manualSync)
            deletionRoutes(deletion)
            scanRoutes(scans)
        }
    }.start(wait = true)
}
