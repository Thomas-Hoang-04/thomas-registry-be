package hub.sync

import hub.registry.ImageConfig
import hub.registry.Manifest

data class Fetched(
    val digest: String,
    val manifest: Manifest,
    val config: ImageConfig?,
)
