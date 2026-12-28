package hub.db

import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import java.sql.Connection

fun connect(path: String): Database {
    val db = Database.connect("jdbc:sqlite:$path?journal_mode=WAL&busy_timeout=5000&jdbc.explicit_readonly=true", "org.sqlite.JDBC")
    TransactionManager.managerFor(db).defaultIsolationLevel = Connection.TRANSACTION_SERIALIZABLE
    return db
}
