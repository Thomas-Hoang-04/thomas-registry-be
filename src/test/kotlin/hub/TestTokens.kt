package hub

import hub.tokens.TokenSigner
import java.time.Clock

val TOKEN_KEY =
    """
    -----BEGIN PRIVATE KEY-----
    MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgx4trP+mYKkVGWeJ5
    tgL4OKMY/Ylvsml74SEqj8/Q3qehRANCAAR+ghrEo2kKY1BiJrycQWbPrkQdVPPB
    C+zJ5y/pFAwf6Szz0dhfFEwPd2rpFS9SdphR4lyVRl5d+CDYa8Ykyg8f
    -----END PRIVATE KEY-----
    """.trimIndent()

val TOKEN_CERT =
    """
    -----BEGIN CERTIFICATE-----
    MIIBjDCCATGgAwIBAgIUZhTmmRyUFLjgYtFdQQ808XOflVwwCgYIKoZIzj0EAwIw
    GjEYMBYGA1UEAwwPdGhvbWFzLWh1Yi10ZXN0MCAXDTI2MTIxODAzNTIzNVoYDzIx
    MjYxMTI0MDM1MjM1WjAaMRgwFgYDVQQDDA90aG9tYXMtaHViLXRlc3QwWTATBgcq
    hkjOPQIBBggqhkjOPQMBBwNCAAR+ghrEo2kKY1BiJrycQWbPrkQdVPPBC+zJ5y/p
    FAwf6Szz0dhfFEwPd2rpFS9SdphR4lyVRl5d+CDYa8Ykyg8fo1MwUTAdBgNVHQ4E
    FgQUwbobWmll64Jr4LGtiVcOSZINcbUwHwYDVR0jBBgwFoAUwbobWmll64Jr4LGt
    iVcOSZINcbUwDwYDVR0TAQH/BAUwAwEB/zAKBggqhkjOPQQDAgNJADBGAiEA7G9b
    PhjAE1LXOS8ddaKIM0VkxFWBu2+varLX3ATLG+gCIQDNvEaVHgbF2SdYMR9LGiMm
    bLJOjWkkAHRbuZX0TCBSog==
    -----END CERTIFICATE-----
    """.trimIndent()

val testSigner = TokenSigner(TOKEN_KEY, TOKEN_CERT, "registry.example.com", Clock.systemUTC())
