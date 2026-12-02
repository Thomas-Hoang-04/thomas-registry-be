package hub

import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.images.builder.Transferable
import org.testcontainers.utility.DockerImageName

const val REGISTRY_PORT = 5000
const val THOMAS_PASSWORD = "thomas-password"
const val BOT_PASSWORD = "bot-password"
const val EVENTS_TOKEN = "events-token"
private const val IMAGE = "registry:3"
private const val HTPASSWD =
    $$"thomas:$2y$10$27j4o/mFg8PO6OJCxm7Th.UtgUPVyrQfkvSP3rQ/AviM/43v5YVTa\n" +
            $$"hub-bot:$2y$10$J1mEW750qWhcb6RIOdrIZuX2JrW2qwMx7ZFqlfELfZ9ouq9j8px5q\n"

private fun config(eventsPort: Int) =
    """
    version: 0.1
    storage:
      filesystem:
        rootdirectory: /var/lib/registry
      delete:
        enabled: true
    http:
      addr: :$REGISTRY_PORT
    auth:
      htpasswd:
        realm: registry
        path: /etc/distribution/htpasswd
    notifications:
      endpoints:
        - name: hub
          url: http://host.testcontainers.internal:$eventsPort/events
          headers:
            Authorization:
              - Bearer $EVENTS_TOKEN
          timeout: 2s
          threshold: 5
          backoff: 30s
          ignoredmediatypes:
            - application/octet-stream
    """.trimIndent()

fun liveRegistry(eventsPort: Int) =
    GenericContainer<Nothing>(DockerImageName.parse(IMAGE)).apply {
        withExposedPorts(REGISTRY_PORT)
        withCopyToContainer(Transferable.of(config(eventsPort)), "/etc/distribution/config.yml")
        withCopyToContainer(Transferable.of(HTPASSWD), "/etc/distribution/htpasswd")
        waitingFor(Wait.forHttp("/v2/").forStatusCode(401))
    }
