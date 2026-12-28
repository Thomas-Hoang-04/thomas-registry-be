package hub.db

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.SQLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

private const val REPLICAS = 3
private const val WRITES = 50

class DbTest {
    @TempDir
    lateinit var dir: Path

    private fun replica() = connect(dir.resolve("hub.db").toString()).also(Migrations::apply).let(::Db)

    private fun count() = SyncState.selectAll().single()[SyncState.lastSyncAt]?.toInt() ?: 0

    @Test
    fun `replicas that read and then write in one transaction wait for each other`() =
        runBlocking {
            val replicas = List(REPLICAS) { replica() }
            replicas
                .map { db ->
                    launch(Dispatchers.IO) {
                        repeat(WRITES) {
                            db.write {
                                val next = count() + 1
                                SyncState.update { it[lastSyncAt] = "$next" }
                            }
                        }
                    }
                }.joinAll()
            assertEquals(REPLICAS * WRITES, replicas.first().read { count() })
        }

    @Test
    fun `a read can't write`() =
        runBlocking<Unit> {
            assertFailsWith<SQLException> { replica().read { SyncState.update { it[stale] = true } } }
        }
}
