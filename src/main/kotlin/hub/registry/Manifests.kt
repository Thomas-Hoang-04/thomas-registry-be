package hub.registry

private val IMAGE_LAYERS = listOf("application/vnd.oci.image.layer.", "application/vnd.docker.image.rootfs.")

val Descriptor.isAttestation
    get() = platform?.os == "unknown" && annotations["vnd.docker.reference.type"] == "attestation-manifest"

val Manifest.kind
    get() = if (isIndex || layers.all { layer -> IMAGE_LAYERS.any(layer.mediaType::startsWith) }) "image" else "artifact"

fun ImageConfig.commands(layers: Int): List<String?> =
    history
        .filterNot { it.emptyLayer }
        .map { it.createdBy }
        .takeIf { it.size == layers }
        .orEmpty()

fun ContainerConfig.run() =
    RunConfig(
        entrypoint = entrypoint,
        cmd = cmd,
        user = user.ifEmpty { null },
        workingDir = workingDir.ifEmpty { null },
        ports = exposedPorts.keys.toList(),
        env = env,
        labels = labels,
    )
