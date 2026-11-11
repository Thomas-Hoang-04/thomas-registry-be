package hub.registry

object MediaTypes {
    const val OCI_INDEX = "application/vnd.oci.image.index.v1+json"
    const val OCI_MANIFEST = "application/vnd.oci.image.manifest.v1+json"
    const val DOCKER_LIST = "application/vnd.docker.distribution.manifest.list.v2+json"
    const val DOCKER_MANIFEST = "application/vnd.docker.distribution.manifest.v2+json"
    const val MANIFESTS = "$OCI_INDEX, $OCI_MANIFEST, $DOCKER_LIST, $DOCKER_MANIFEST"
}
