package hub

import hub.accounts.AccountsService
import hub.accounts.NewSystemAccount
import hub.accounts.SystemAccountsService
import hub.auth.AuthService
import hub.auth.SignIn
import hub.auth.User
import hub.db.Db
import hub.db.Migrations
import hub.db.connect
import hub.db.scalar
import hub.db.update
import hub.deletion.DeletionService
import hub.events.BotRules
import hub.events.EventService
import hub.events.PullCounter
import hub.events.TRIVY_AGENT
import hub.events.eventPlugins
import hub.events.eventRoutes
import hub.http.ApiException
import hub.http.RegistryRefusal
import hub.http.TagsChanged
import hub.registry.RegistryClient
import hub.registry.hubAgent
import hub.registry.registryHttp
import hub.retention.RetentionRunner
import hub.retention.RetentionService
import hub.retention.RuleBody
import hub.sync.IndexQueue
import hub.sync.SyncService
import hub.tokens.Access
import hub.tokens.AccessTokenService
import hub.tokens.NewToken
import hub.tokens.Scope
import hub.tokens.TokenService
import io.ktor.client.engine.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.routing.routing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.io.TempDir
import org.testcontainers.DockerClientFactory
import org.testcontainers.Testcontainers
import java.nio.file.Path
import java.sql.Connection
import java.time.Clock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val VERSION = "0.3.0"
private const val REPO = "team/app"
private const val CI_REPO = "team/ci"
private const val TWO_STEP =
    """
    INSERT INTO mfa_totp (username, secret_enc, last_step, created_at) VALUES ('thomas', x'00', 1, '2026-12-26T00:00:00Z');
    INSERT INTO mfa_recovery_codes (username, code_hash) VALUES ('thomas', 'a');
    """
private val WAIT = 30.seconds
private val POLL = 200.milliseconds

class LiveRegistryTest {
    @TempDir
    lateinit var dir: Path

    private lateinit var database: Database

    private fun read(sql: String): String = transaction(database) { (connection.connection as Connection).scalar(sql) }

    private fun write(
        @Suppress("SameParameterValue") sql: String,
    ) = transaction(database) { (connection.connection as Connection).update(sql) }

    private suspend fun until(
        sql: String,
        expected: String,
    ) = withTimeout(WAIT) { while (read(sql) != expected) delay(POLL) }

    @Test
    fun `a real registry's events set owners, count one pull, leave the hub's own reads out, and take an added account`() =
        runBlocking {
            database = connect(dir.resolve("hub.db").toString())
            Migrations.apply(database)
            val db = Db(database)
            val bridge =
                DockerClientFactory
                    .instance()
                    .client()
                    .inspectNetworkCmd()
                    .withNetworkId("bridge")
                    .exec()
                    .ipam.config
                    .first()
            val rules = BotRules(bridge.subnet, hubAgent(VERSION), TRIVY_AGENT)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            lateinit var sync: SyncService
            val queue = IndexQueue(scope) { sync.repo(it) }
            val events = EventService(db, "hub-bot", rules, PullCounter(db), queue)
            val server =
                embeddedServer(Netty, port = 0) {
                    eventPlugins(EVENTS_TOKEN)
                    routing { eventRoutes(queue, events) }
                }.start()
            val port =
                server.engine
                    .resolvedConnectors()
                    .first()
                    .port
            Testcontainers.exposeHostPorts(port)
            liveRegistry(port).use { registry ->
                registry.start()
                val base = "http://${registry.host}:${registry.getMappedPort(REGISTRY_PORT)}"
                val client = RegistryClient(registryHttp(CIO.create(), VERSION), base, "hub-bot", testSigner)
                sync = SyncService(db, client, Clock.systemUTC())
                val htpasswd = htpasswdOf(dir, "thomas")
                val auth = AuthService(db, htpasswd, emptySet(), setOf("hub-bot"), "registry.example.com", Clock.systemUTC())
                val tokens = TokenService(db, htpasswd, testSigner, setOf("hub-bot"), "hub.example.com", Clock.systemUTC())
                val push = tokens.issue("thomas", "right", listOf("repository:$REPO:pull,push"), "test").token
                val docker = LiveClient(base).apply { token = push }

                assertFailsWith<ApiException> { auth.signIn("thomas", "wrong") }
                val session = (auth.signIn("thomas", "right") as SignIn.Done).sessionId

                val index = docker.push(REPO, "1.0")
                until("SELECT COUNT(*) FROM image_platforms WHERE index_digest = '$index'", "3")
                assertEquals("thomas", read("SELECT pushed_by FROM tags WHERE repo = '$REPO' AND tag = '1.0'"))
                assertEquals("thomas", read("SELECT pushed_by FROM repo_images WHERE repo = '$REPO' AND digest = '$index'"))
                assertEquals("1", read("SELECT COUNT(*) FROM image_platforms WHERE index_digest = '$index' AND is_attestation = 1"))
                assertEquals("1.0 PUT", read("SELECT group_concat(tag || ' ' || method) FROM activity WHERE action = 'push'"))
                val arm64 = read("SELECT platform_digest FROM image_platforms WHERE arch = 'arm64'")
                assertEquals("""["8080/tcp"]""", read("SELECT json_extract(config, '$.ports') FROM images WHERE digest = '$arm64'"))

                docker.pull(REPO, "1.0", index, arm64)
                sync.run()
                docker.tag(REPO, "marker")
                until("SELECT coalesce(max(pushed_by), '') FROM tags WHERE tag = 'marker'", "thomas")
                assertEquals(
                    "1.0 GET ${bridge.gateway}",
                    read("SELECT group_concat(tag || ' ' || method || ' ' || source_addr) FROM activity WHERE action = 'pull'"),
                )
                assertEquals("1", read("SELECT pull_count FROM tags WHERE repo = '$REPO' AND tag = '1.0'"))
                assertEquals("0", read("SELECT pull_count FROM repo_images WHERE repo = '$REPO' AND digest = '$index'"))
                assertEquals("0", read("SELECT COUNT(*) FROM activity WHERE actor = 'hub-bot'"))

                docker.token = testSigner.sign("thomas", listOf(Access("repository", REPO, listOf("delete"))))
                docker.untag(REPO, "marker")
                docker.token = push
                until("SELECT COUNT(*) FROM activity WHERE action = 'delete'", "1")
                assertEquals("marker", read("SELECT tag FROM activity WHERE action = 'delete' AND digest IS NULL"))

                val accounts = AccountsService(db, htpasswd, emptySet(), "hub-bot", Clock.systemUTC())
                val dan = accounts.add(User("thomas", true), "dan")
                auth.signIn(dan.username, dan.password)
                assertEquals("1", read("SELECT COUNT(*) FROM activity WHERE action = 'sign_in' AND actor = 'dan'"))

                val deletion = DeletionService(db, client, Clock.systemUTC(), SharedLock(dir.resolve("deletions.lock")))
                val thomas = User("thomas", true)
                until("SELECT COUNT(*) FROM tags WHERE tag = 'marker'", "0")
                docker.tag(REPO, "2.0")
                until("SELECT coalesce(max(pushed_by), '') FROM tags WHERE tag = '2.0'", "thomas")
                val notOwner = assertFailsWith<ApiException> { deletion.removeTag(User("dan", false), REPO, "2.0") }
                assertEquals("not_owner", notOwner.code)
                val changed = assertFailsWith<TagsChanged> { deletion.deleteImage(thomas, REPO, index, setOf("1.0")) }
                assertEquals(listOf("2.0", "1.0"), changed.tags)
                deletion.removeTag(thomas, REPO, "2.0")
                assertEquals(listOf("1.0"), client.tags(REPO))
                deletion.deleteImage(thomas, REPO, index, setOf("1.0"))
                assertEquals(null, client.digestOf(REPO, "1.0"))
                assertEquals(
                    "remove_tag delete_image",
                    read(
                        "SELECT group_concat(action, ' ') FROM " +
                            "(SELECT action FROM activity WHERE action IN ('remove_tag', 'delete_image') ORDER BY id)",
                    ),
                )

                write(TWO_STEP)
                val refused = assertFailsWith<RegistryRefusal> { tokens.issue("thomas", "right", listOf("repository:$REPO:pull"), "test") }
                assertEquals("UNAUTHORIZED", refused.code)

                val accessTokens = AccessTokenService(db, Clock.systemUTC())
                val writeToken = accessTokens.create(thomas, session, NewToken("Workstation", "write", 30)).token
                val readToken = accessTokens.create(thomas, session, NewToken("Jetson", "read", 30)).token
                val ask = listOf("repository:$CI_REPO:pull,push")
                docker.token = tokens.issue("thomas", writeToken, ask, "test").token
                docker.push(CI_REPO, "1.0")
                until("SELECT coalesce(max(pushed_by), '') FROM tags WHERE repo = '$CI_REPO'", "thomas")
                docker.token = tokens.issue("thomas", readToken, ask, "test").token
                docker.tag(CI_REPO, "read-only")
                assertEquals(null, client.digestOf(CI_REPO, "read-only"))
                assertEquals("2", read("SELECT COUNT(*) FROM access_tokens WHERE last_used_addr = 'test'"))

                val machines = SystemAccountsService(db, htpasswd, "hub-bot", Clock.systemUTC())
                val ciSecret = machines.add(thomas, NewSystemAccount("ci-test", null, listOf(Scope("scratch/*", "push")))).secret
                docker.token = tokens.issue("ci-test", ciSecret, listOf("repository:scratch/app:pull,push"), "test").token
                docker.push("scratch/app", "1.0")
                until("SELECT coalesce(max(pushed_by), '') FROM tags WHERE repo = 'scratch/app'", "ci-test")
                docker.token = tokens.issue("ci-test", ciSecret, listOf("repository:$CI_REPO:pull,push"), "test").token
                docker.tag(CI_REPO, "from-ci")
                assertEquals(null, client.digestOf(CI_REPO, "from-ci"))

                docker.token = tokens.issue("thomas", writeToken, ask, "test").token
                write("UPDATE tags SET pushed_at = '2026-11-01T00:00:00Z' WHERE repo = '$CI_REPO' AND tag = '1.0'")
                docker.tag(CI_REPO, "2.0")
                until("SELECT coalesce(max(pushed_by), '') FROM tags WHERE repo = '$CI_REPO' AND tag = '2.0'", "thomas")
                val retention = RetentionService(db, Clock.systemUTC())
                retention.save(thomas, CI_REPO, RuleBody("live", 1, null, emptyList()))
                RetentionRunner(db, client, retention, Clock.systemUTC(), deletion.guard).run()
                assertEquals(listOf("2.0"), client.tags(CI_REPO))
                assertEquals(
                    "1.0 retention custom",
                    read("SELECT group_concat(tag || ' ' || actor || ' ' || target) FROM activity WHERE action = 'cleanup'"),
                )
            }
            server.stop()
            scope.cancel()
        }
}
