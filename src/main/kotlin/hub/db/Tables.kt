@file:Suppress("ExposedReference")

package hub.db

import org.jetbrains.exposed.v1.core.Table

private const val PUBLIC_KEY_BYTES = 2048

object Sessions : Table("sessions") {
    val idHash = text("id_hash")
    val username = text("username")
    val createdAt = text("created_at")
    val expiresAt = text("expires_at")
    val passwordAt = text("password_at").nullable()
    val wrongPasswords = integer("wrong_passwords")
    val mfaSetup = bool("mfa_setup")
}

object Activity : Table("activity") {
    val at = text("at")
    val origin = text("source")
    val action = text("action")
    val repo = text("repo").nullable()
    val tag = text("tag").nullable()
    val digest = text("digest").nullable()
    val actor = text("actor").nullable()
    val target = text("target").nullable()
    val userAgent = text("user_agent").nullable()
    val sourceAddr = text("source_addr").nullable()
    val method = text("method").nullable()
    val unexpected = text("unexpected").nullable()
}

object Passkeys : Table("passkeys") {
    val credentialId = text("credential_id")
    val username = text("username")
    val publicKey = binary("public_key", PUBLIC_KEY_BYTES)
    val signCount = long("sign_count")
    val transports = text("transports").nullable()
    val aaguid = text("aaguid").nullable()
    val backedUp = bool("backed_up")
    val nickname = text("nickname")
    val createdAt = text("created_at")
    val lastUsedAt = text("last_used_at").nullable()
}

object MfaTotp : Table("mfa_totp") {
    val username = text("username")
    val secretEnc = binary("secret_enc")
    val lastStep = long("last_step")
    val createdAt = text("created_at")
    val passkeyFirst = bool("passkey_first").default(false)
}

object MfaRecoveryCodes : Table("mfa_recovery_codes") {
    val username = text("username")
    val codeHash = text("code_hash")
    val usedAt = text("used_at").nullable()
}

object AccessTokens : Table("access_tokens") {
    val id = text("id")
    val username = text("username")
    val name = text("name")
    val tokenHash = text("token_hash")
    val scope = text("scope")
    val createdAt = text("created_at")
    val expiresAt = text("expires_at").nullable()
    val lastUsedAt = text("last_used_at").nullable()
    val lastUsedAddr = text("last_used_addr").nullable()
}

object SystemAccounts : Table("system_accounts") {
    val username = text("username")
    val description = text("description").nullable()
    val scopes = text("scopes")
    val secretHash = text("secret_hash")
    val createdBy = text("created_by")
    val createdAt = text("created_at")
    val lastUsedAt = text("last_used_at").nullable()
}

object Tags : Table("tags") {
    val repo = text("repo")
    val tag = text("tag")
    val digest = text("digest")
    val firstSeenAt = text("first_seen_at")
    val pushedAt = text("pushed_at").nullable()
    val pushedBy = text("pushed_by").nullable()
    val pullCount = integer("pull_count")
}

object Images : Table("images") {
    val digest = text("digest")
    val mediaType = text("media_type")
    val kind = text("kind")
    val createdAt = text("created_at").nullable()
    val os = text("os").nullable()
    val arch = text("arch").nullable()
    val variant = text("variant").nullable()
    val config = text("config").nullable()
}

object RepoImages : Table("repo_images") {
    val repo = text("repo")
    val digest = text("digest")
    val pullCount = integer("pull_count")
}

object ImagePlatforms : Table("image_platforms") {
    val indexDigest = text("index_digest")
    val platformDigest = text("platform_digest")
    val os = text("os").nullable()
    val arch = text("arch").nullable()
    val variant = text("variant").nullable()
    val isAttestation = bool("is_attestation")
}

object ManifestBlobs : Table("manifest_blobs") {
    val manifestDigest = text("manifest_digest")
    val position = integer("position")
    val blobDigest = text("blob_digest")
    val role = text("role")
    val mediaType = text("media_type")
    val sizeBytes = long("size_bytes")
    val command = text("command").nullable()
}

object Readmes : Table("readmes") {
    val repo = text("repo")
    val markdown = text("markdown")
    val updatedBy = text("updated_by")
    val updatedAt = text("updated_at")
}

object ReadmeImages : Table("readme_images") {
    val id = text("id")
    val repo = text("repo")
    val mediaType = text("media_type")
    val bytes = binary("bytes")
    val sizeBytes = integer("size_bytes")
    val uploadedBy = text("uploaded_by")
    val uploadedAt = text("uploaded_at")
}

object RetentionRules : Table("retention_rules") {
    val scope = text("scope")
    val mode = text("mode")
    val keepNewest = integer("keep_newest")
    val olderThanDays = integer("older_than_days").nullable()
    val protect = text("protect")
    val updatedBy = text("updated_by").nullable()
    val updatedAt = text("updated_at").nullable()
}

object Scans : Table("scans") {
    val digest = text("digest")
    val status = text("status")
    val startedAt = text("started_at").nullable()
    val scannedAt = text("scanned_at").nullable()
    val dbUpdatedAt = text("db_updated_at").nullable()
    val error = text("error").nullable()
    val attempts = integer("attempts")
}

object ScanFindings : Table("scan_findings") {
    val digest = text("digest")
    val vulnId = text("vuln_id")
    val pkgName = text("pkg_name")
    val installed = text("installed")
    val pkgPath = text("pkg_path")
    val severity = text("severity")
    val fixed = text("fixed").nullable()
    val title = text("title").nullable()
    val url = text("url").nullable()
    val description = text("description").nullable()
    val cvssScore = double("cvss_score").nullable()
    val cvssVector = text("cvss_vector").nullable()
    val publishedAt = text("published_at").nullable()
    val status = text("status").nullable()
}

object SyncState : Table("sync_state") {
    val lastSyncAt = text("last_sync_at").nullable()
    val stale = bool("stale")
}
