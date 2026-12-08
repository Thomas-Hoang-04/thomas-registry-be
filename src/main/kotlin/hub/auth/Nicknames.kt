package hub.auth

private const val FALLBACK = "Passkey"
private val PROVIDERS =
    mapOf(
        "53414d53-554e-4700-0000-000000000000" to "Samsung Pass",
        "ea9b8d66-4d01-1d21-3ce4-b6b48cb575d4" to "Google Password Manager",
        "fbfc3007-154e-4ecc-8c0b-6e020557d7bd" to "iCloud Keychain",
        "08987058-cadc-4b81-b6e1-30de50dcbe96" to "Windows Hello",
        "9ddd1817-af5a-4672-a2b9-3e3dd95000a9" to "Windows Hello",
        "6028b017-b1d4-4c02-b4b3-afcdafc96bb2" to "Windows Hello",
    )
private val SHORT_NAMES =
    mapOf(
        "Google Password Manager" to "Google",
        "iCloud Keychain" to "iCloud",
    )
private val BROWSERS =
    listOf(
        "Edg/" to "Edge",
        "SamsungBrowser/" to "Samsung Internet",
        "Firefox/" to "Firefox",
        "Chrome/" to "Chrome",
        "Safari/" to "Safari",
    )
private val SYSTEMS =
    listOf(
        "Windows" to "Windows",
        "Android" to "Android",
        "iPhone" to "iPhone",
        "iPad" to "iPad",
        "Mac OS X" to "macOS",
        "CrOS" to "ChromeOS",
        "Linux" to "Linux",
    )

fun provider(aaguid: String?): String? = PROVIDERS[aaguid]?.let { SHORT_NAMES[it] ?: it }

fun nickname(
    aaguid: String,
    userAgent: String,
): String {
    val browser = BROWSERS.firstOrNull { it.first in userAgent }?.second
    val system = SYSTEMS.firstOrNull { it.first in userAgent }?.second
    return PROVIDERS[aaguid] ?: if (browser != null && system != null) "$browser on $system" else FALLBACK
}
