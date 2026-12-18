package hub

import hub.db.update
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.sql.Connection

fun skipTwoStepSetup(database: Database) =
    transaction(database) {
        (connection.connection as Connection).update(
            "CREATE TRIGGER skip_setup AFTER INSERT ON sessions BEGIN UPDATE sessions SET mfa_setup = 0; END",
        )
    }
