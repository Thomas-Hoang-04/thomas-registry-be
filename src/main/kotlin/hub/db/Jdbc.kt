@file:Suppress("SqlSourceToSinkFlow")

package hub.db

import java.sql.Connection

fun Connection.update(sql: String) {
    createStatement().use { it.executeUpdate(sql) }
}

fun Connection.scalar(sql: String): String =
    createStatement().use { statement ->
        statement.executeQuery(sql).use {
            it.next()
            it.getString(1)
        }
    }
