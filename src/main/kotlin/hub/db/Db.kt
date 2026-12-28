package hub.db

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

private const val READERS = 4

class Db(
    private val database: Database,
) {
    private val writer = Dispatchers.IO.limitedParallelism(1)
    private val readers = Dispatchers.IO.limitedParallelism(READERS)

    suspend fun <T> write(block: JdbcTransaction.() -> T): T = withContext(writer) { transaction(database) { block() } }

    suspend fun <T> read(block: JdbcTransaction.() -> T): T = withContext(readers) { transaction(database, readOnly = true) { block() } }
}
