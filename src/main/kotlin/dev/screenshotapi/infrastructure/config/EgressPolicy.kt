package dev.screenshotapi.infrastructure.config

import java.net.Inet4Address
import java.net.InetAddress

/**
 * Decides which network destinations the service may reach on behalf of a user
 * (pages to capture and webhook deliveries).
 *
 * @param allowPrivateNetworks opt-in for self-hosted setups that capture internal sites
 * @param allowedPorts empty means any port
 */
data class EgressPolicy(
    val allowPrivateNetworks: Boolean = false,
    val allowedPorts: Set<Int> = DEFAULT_PORTS
) {
    fun isAddressAllowed(address: InetAddress): Boolean = allowPrivateNetworks || isPublic(address)

    fun isPortAllowed(port: Int): Boolean = allowedPorts.isEmpty() || port in allowedPorts

    companion object {
        val DEFAULT_PORTS = setOf(80, 443)

        fun load(): EgressPolicy = EgressPolicy(
            allowPrivateNetworks = System.getenv("EGRESS_ALLOW_PRIVATE_NETWORKS")?.toBoolean() ?: false,
            allowedPorts = System.getenv("EGRESS_ALLOWED_PORTS")?.takeIf { it.isNotBlank() }
                ?.let { value -> if (value.trim() == "*") emptySet() else value.split(",").map { it.trim().toInt() }.toSet() }
                ?: DEFAULT_PORTS
        )

        fun isPublic(address: InetAddress): Boolean {
            val b = address.address.map { it.toInt() and 0xff }
            return if (address is Inet4Address) isPublicV4(b) else isPublicV6(b)
        }

        private fun isPublicV4(b: List<Int>): Boolean = when {
            b[0] == 0 || b[0] == 10 || b[0] == 127 -> false
            b[0] == 100 && b[1] in 64..127 -> false             // carrier-grade NAT, some cloud metadata
            b[0] == 169 && b[1] == 254 -> false                 // link-local, cloud metadata
            b[0] == 172 && b[1] in 16..31 -> false
            b[0] == 192 && b[1] == 168 -> false
            b[0] == 192 && b[1] == 0 && b[2] in setOf(0, 2) -> false
            b[0] == 198 && b[1] in 18..19 -> false              // benchmarking
            b[0] == 198 && b[1] == 51 && b[2] == 100 -> false   // documentation
            b[0] == 203 && b[1] == 0 && b[2] == 113 -> false    // documentation
            b[0] >= 224 -> false                                // multicast, reserved, broadcast
            else -> true
        }

        /** Only global unicast (2000::/3), minus the ranges that embed or tunnel to IPv4. */
        private fun isPublicV6(b: List<Int>): Boolean = when {
            b[0] and 0xe0 != 0x20 -> false
            b[0] == 0x20 && b[1] == 0x02 -> false                                       // 6to4
            b[0] == 0x20 && b[1] == 0x01 && b[2] == 0 && b[3] == 0 -> false             // Teredo
            b[0] == 0x20 && b[1] == 0x01 && b[2] == 0x0d && b[3] == 0xb8 -> false       // documentation
            else -> true
        }
    }
}
