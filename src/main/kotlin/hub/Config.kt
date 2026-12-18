package hub

import java.time.ZoneId

data class Config(
    val registryUrl: String,
    val registryPublicHost: String,
    val registryUser: String,
    val registryPassword: String,
    val backendSubnet: String,
    val htpasswdPath: String,
    val dbPath: String,
    val gcStateDir: String,
    val registryDataDir: String,
    val trivyServer: String,
    val trivyToken: String,
    val hubOrigin: String,
    val hubAdmins: Set<String>,
    val eventsToken: String,
    val sessionSignKey: String,
    val sessionEncryptKey: String,
    val mfaEncryptKey: String,
    val zone: ZoneId,
) {
    companion object {
        fun fromEnv(env: Map<String, String>): Config {
            fun read(name: String) = env[name] ?: error("Missing env var $name")
            return Config(
                registryUrl = read("REGISTRY_URL"),
                registryPublicHost = read("REGISTRY_PUBLIC_HOST"),
                registryUser = read("REGISTRY_USER"),
                registryPassword = read("REGISTRY_PASSWORD"),
                backendSubnet = read("BACKEND_SUBNET"),
                htpasswdPath = read("HTPASSWD_PATH"),
                dbPath = read("DB_PATH"),
                gcStateDir = read("GC_STATE_DIR"),
                registryDataDir = read("REGISTRY_DATA_DIR"),
                trivyServer = read("TRIVY_SERVER"),
                trivyToken = read("TRIVY_TOKEN"),
                hubOrigin = read("HUB_ORIGIN"),
                hubAdmins = read("HUB_ADMINS").split(",").toSet(),
                eventsToken = read("EVENTS_TOKEN"),
                sessionSignKey = read("SESSION_SIGN_KEY"),
                sessionEncryptKey = read("SESSION_ENCRYPT_KEY"),
                mfaEncryptKey = read("MFA_ENCRYPT_KEY"),
                zone = ZoneId.of(read("TZ")),
            )
        }
    }
}
