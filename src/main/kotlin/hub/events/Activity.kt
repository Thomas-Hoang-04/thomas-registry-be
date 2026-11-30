package hub.events

import hub.db.Activity
import org.jetbrains.exposed.v1.jdbc.insert

fun record(
    event: Event,
    imageDigest: String?,
    broken: String? = null,
) {
    Activity.insert {
        it[at] = event.at.toString()
        it[origin] = "registry"
        it[action] = event.action
        it[repo] = event.target.repository
        it[tag] = event.target.tag
        it[digest] = imageDigest
        it[actor] = event.actor.name
        it[userAgent] = event.request.userAgent
        it[sourceAddr] = event.addr
        it[method] = event.request.method
        it[unexpected] = broken
    }
}
