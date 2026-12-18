package hub

import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

private val ENV =
    mapOf(
        "REGISTRY_URL" to "http://registry:5000",
        "REGISTRY_PUBLIC_HOST" to "registry.example.com",
        "REGISTRY_USER" to "hub-bot",
        "BACKEND_SUBNET" to "172.28.0.0/24",
        "HTPASSWD_PATH" to "/auth/htpasswd",
        "DB_PATH" to "/data/hub.db",
        "GC_STATE_DIR" to "/gc",
        "REGISTRY_DATA_DIR" to "/registry-data",
        "TRIVY_SERVER" to "http://trivy:4954",
        "TRIVY_TOKEN" to "trivy-token",
        "HUB_ORIGIN" to "https://hub.example.com",
        "HUB_ADMINS" to "thomas,minh",
        "EVENTS_TOKEN" to "events-token",
        "SESSION_SIGN_KEY" to "sign-key",
        "SESSION_ENCRYPT_KEY" to "encrypt-key",
        "MFA_ENCRYPT_KEY" to "mfa-key",
        "TOKEN_KEY_PATH" to "/keys/token.key",
        "TOKEN_CERT_PATH" to "/auth/token.pem",
        "TZ" to "Asia/Ho_Chi_Minh",
    )

class ConfigTest {
    @Test
    fun `reads every variable`() {
        val config = Config.fromEnv(ENV)
        assertEquals("https://hub.example.com", config.hubOrigin)
        assertEquals(setOf("thomas", "minh"), config.hubAdmins)
        assertEquals(ZoneId.of("Asia/Ho_Chi_Minh"), config.zone)
    }

    @Test
    fun `fails on the first missing variable`() {
        val error = assertFailsWith<IllegalStateException> { Config.fromEnv(ENV - "REGISTRY_URL" - "HUB_ORIGIN") }
        assertEquals("Missing env var REGISTRY_URL", error.message)
    }
}
