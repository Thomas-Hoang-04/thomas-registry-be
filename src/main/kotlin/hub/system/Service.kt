package hub.system

import hub.registry.RegistryClient
import hub.registry.RegistryUnavailable

class SystemService(
    private val registry: RegistryClient,
) {
    suspend fun health(): Health {
        val up =
            try {
                registry.ping()
            } catch (_: RegistryUnavailable) {
                false
            }
        return Health(if (up) "up" else "down", null)
    }
}
