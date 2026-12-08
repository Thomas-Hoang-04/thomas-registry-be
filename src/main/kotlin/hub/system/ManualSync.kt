package hub.system

import hub.auth.User
import hub.db.Activity
import hub.db.Db
import org.jetbrains.exposed.v1.jdbc.insert
import java.time.Clock
import java.time.temporal.ChronoUnit

class ManualSync(
    private val db: Db,
    private val clock: Clock,
    private val start: () -> Unit,
) {
    suspend fun request(admin: User) {
        db.write {
            Activity.insert {
                it[at] = clock.instant().truncatedTo(ChronoUnit.SECONDS).toString()
                it[origin] = "hub"
                it[action] = "sync"
                it[actor] = admin.name
            }
        }
        start()
    }
}
