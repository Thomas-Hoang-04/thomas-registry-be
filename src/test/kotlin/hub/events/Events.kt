package hub.events

const val HUB_AGENT = "thomas-hub/0.3.0"
const val TRIVY_AGENT = "trivy/0.76.1"
const val DOCKER_AGENT = "docker/27.3.1 go/go1.22.7 git-commit/41ca978 kernel/6.8.0 os/linux arch/arm64"
const val INSIDE = "172.28.0.5:41234"
const val OUTSIDE = "203.0.113.7"

fun event(
    action: String,
    repo: String = "team/app",
    tag: String? = null,
    digest: String = "",
    actor: String = "thomas",
    addr: String = OUTSIDE,
    agent: String = DOCKER_AGENT,
    method: String = "GET",
    at: String = "2026-11-12T03:00:05.123456789Z",
) = Event(at, action, Target(repo, digest, tag), Request(addr, method, agent), Actor(actor))
