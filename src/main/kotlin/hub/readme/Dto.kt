package hub.readme

import kotlinx.serialization.Serializable

@Serializable
data class Readme(
    val markdown: String?,
    val updatedBy: String?,
    val updatedAt: String?,
    val canEdit: Boolean,
)

@Serializable
data class ReadmeBody(
    val markdown: String,
)

@Serializable
data class ReadmeImage(
    val id: String,
    val url: String,
    val sizeBytes: Int,
)

class StoredImage(
    val mediaType: String,
    val bytes: ByteArray,
)
