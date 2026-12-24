package hub.events

import hub.db.Activity
import hub.db.Db
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import java.time.Clock
import java.time.temporal.ChronoUnit

private const val KEEP_DAYS = 90L

class ActivityPrune(
    private val db: Db,
    private val clock: Clock,
) {
    suspend fun run() {
        val oldest =
            clock
                .instant()
                .minus(KEEP_DAYS, ChronoUnit.DAYS)
                .truncatedTo(ChronoUnit.SECONDS)
                .toString()
        db.write { Activity.deleteWhere { (origin eq "registry") and (at less oldest) } }
    }
}
