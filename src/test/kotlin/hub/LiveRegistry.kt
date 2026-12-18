package hub

import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.images.builder.Transferable
import org.testcontainers.utility.DockerImageName

const val REGISTRY_PORT = 5000
const val EVENTS_TOKEN = "events-token"
private const val IMAGE = "registry:3"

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
      token:
        realm: http://hub.example.com/token
        service: registry.example.com
        issuer: thomas-hub
        rootcertbundle: /etc/distribution/token.pem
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
        withCopyToContainer(Transferable.of(TOKEN_CERT), "/etc/distribution/token.pem")
        waitingFor(Wait.forHttp("/v2/").forStatusCode(401))
    }
