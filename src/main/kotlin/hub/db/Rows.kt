package hub.db

import org.jetbrains.exposed.v1.core.IntegerColumnType
import org.jetbrains.exposed.v1.core.TextColumnType
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import java.sql.ResultSet

fun <T> JdbcTransaction.rows(
    sql: String,
    vararg args: Any,
    map: (ResultSet) -> T,
): List<T> =
    exec(sql, args.map { (if (it is Int) IntegerColumnType() else TextColumnType()) to it }, StatementType.SELECT) { rs ->
        buildList { while (rs.next()) add(map(rs)) }
    }!!
