package hub.db

import org.jetbrains.exposed.v1.core.Table

object Sessions : Table("sessions") {
    val idHash = text("id_hash")
    val username = text("username")
    val createdAt = text("created_at")
    val expiresAt = text("expires_at")
    val lastSeenAt = text("last_seen_at")
    val passwordAt = text("password_at").nullable()
}

object Activity : Table("activity") {
    val at = text("at")
    val origin = text("source")
    val action = text("action")
    val actor = text("actor").nullable()
}
