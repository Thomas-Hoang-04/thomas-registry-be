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
    fun `applies each migration once, however often it runs`() {
        val db = connect(dir.resolve("hub.db").toString())
        Migrations.apply(db)
        Migrations.apply(db)
        transaction(db) {
            val jdbc = connection.connection as Connection
            assertEquals("3", jdbc.scalar("SELECT COUNT(*) FROM schema_version"))
            assertEquals("12", jdbc.scalar("SELECT COUNT(*) FROM sqlite_master WHERE type = 'table'"))
            assertEquals("10", jdbc.scalar("SELECT keep_newest FROM retention_rules WHERE scope = '_default'"))
            assertEquals("0", jdbc.scalar("SELECT COUNT(*) FROM pragma_table_info('sessions') WHERE name = 'last_seen_at'"))
            val added = "SELECT group_concat(name, ' ') FROM pragma_table_info('images') WHERE cid > 3"
            assertEquals("os arch variant config", jdbc.scalar(added))
            assertEquals("wal", jdbc.scalar("PRAGMA journal_mode"))
        }
    }
}
