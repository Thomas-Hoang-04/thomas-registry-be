package hub.events

import java.math.BigInteger
import java.net.InetAddress

class BotRules(
    subnet: String,
    private val hubAgent: String,
    private val trivyAgent: String,
) {
    private val network = InetAddress.getByName(subnet.substringBefore("/")).address
    private val hostBits = network.size * Byte.SIZE_BITS - subnet.substringAfter("/").toInt()

    fun broken(pull: Event): String? {
        val agent = pull.request.userAgent
        val byDigest = pull.target.tag == null && pull.request.method == "GET"
        return when {
            !inside(pull.addr) -> "address"
            agent != hubAgent && agent != trivyAgent -> "client"
            !byDigest && !(agent == hubAgent && pull.request.method == "HEAD") -> "request"
            else -> null
        }
    }

    fun fromTrivy(pull: Event) = pull.request.userAgent == trivyAgent

    private fun inside(addr: String): Boolean {
        val bytes = InetAddress.getByName(addr).address
        return bytes.size == network.size && prefix(bytes) == prefix(network)
    }

    private fun prefix(bytes: ByteArray) = BigInteger(1, bytes).shiftRight(hostBits)
}
