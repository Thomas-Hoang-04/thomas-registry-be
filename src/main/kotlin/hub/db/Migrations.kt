package hub.db

import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.slf4j.LoggerFactory
import java.sql.Connection
import java.time.Instant

object Migrations {
    private val files = listOf("registry_v1.sql", "registry_v2.sql", "registry_v3.sql", "registry_v4.sql", "registry_v5.sql")
    private val log = LoggerFactory.getLogger(Migrations::class.java)

    fun apply(db: Database) {
        transaction(db) {
            val jdbc = connection.connection as Connection
            val applied = applied(jdbc)
            files.drop(applied).forEachIndexed { i, file ->
                jdbc.update(Migrations::class.java.getResource("/db/migration/$file")!!.readText())
                jdbc.update("INSERT INTO schema_version (version, applied_at) VALUES (${applied + i + 1}, '${Instant.now()}')")
                log.info("Applied $file")
            }
        }
    }

    private fun applied(jdbc: Connection): Int {
        if (jdbc.scalar("SELECT COUNT(*) FROM sqlite_master WHERE name = 'schema_version'") == "0") return 0
        return jdbc.scalar("SELECT COUNT(*) FROM schema_version").toInt()
    }
}
