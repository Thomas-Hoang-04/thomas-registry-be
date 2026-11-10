package hub.db

import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.Connection
import kotlin.test.Test
import kotlin.test.assertEquals

class MigrationsTest {
    @TempDir
    lateinit var dir: Path

    @Test
    fun `applies V001 once, however often it runs`() {
        val db = connect(dir.resolve("hub.db").toString())
        Migrations.apply(db)
        Migrations.apply(db)
        transaction(db) {
            val jdbc = connection.connection as Connection
            assertEquals("1", jdbc.scalar("SELECT COUNT(*) FROM schema_version"))
            assertEquals("12", jdbc.scalar("SELECT COUNT(*) FROM sqlite_master WHERE type = 'table'"))
            assertEquals("10", jdbc.scalar("SELECT keep_newest FROM retention_rules WHERE scope = '_default'"))
            assertEquals("wal", jdbc.scalar("PRAGMA journal_mode"))
        }
    }
}
