package io.concordsurge.core.service

import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Resolves active non-loopback, non-TUN LAN IPv4 addresses (e.g. Wi-Fi, hotspot, Ethernet)
 * so LAN clients can connect to Concord's proxy listeners when `allow-lan` is enabled.
 */
object LanAddressResolver {

    data class InterfaceCandidate(
        val interfaceName: String,
        val ipv4Address: String,
        val isUp: Boolean = true,
        val isLoopback: Boolean = false,
        val isPointToPoint: Boolean = false,
    )

    private val EXCLUDED_IFACE_PREFIXES = listOf(
        "lo",
        "tun",
        "tap",
        "utun",
        "ppp",
        "wg",
        "tailscale",
        "dummy",
        "ip_vti",
        "sit",
    )

    private val PREFERRED_LAN_IFACE_PREFIXES = listOf(
        "wlan",
        "swlan",
        "ap",
        "softap",
        "eth",
        "en",
        "rndis",
        "usb",
    )

    /** Enumerates live device network interfaces and returns prioritized LAN IPv4 addresses. */
    fun resolveActiveLanIpv4Addresses(): List<String> {
        val candidates = mutableListOf<InterfaceCandidate>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                val name = iface.name.orEmpty()
                val isUp = runCatching { iface.isUp }.getOrDefault(false)
                val isLoopback = runCatching { iface.isLoopback }.getOrDefault(false)
                val isP2p = runCatching { iface.isPointToPoint }.getOrDefault(false)
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr !is Inet4Address) continue
                    val host = addr.hostAddress?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                    candidates += InterfaceCandidate(
                        interfaceName = name,
                        ipv4Address = host,
                        isUp = isUp,
                        isLoopback = isLoopback || addr.isLoopbackAddress,
                        isPointToPoint = isP2p,
                    )
                }
            }
        }
        return resolveLanIpv4Addresses(candidates)
    }

    /** Pure-JVM filter and ranking over [candidates], easy to unit test without sockets. */
    fun resolveLanIpv4Addresses(candidates: List<InterfaceCandidate>): List<String> {
        return candidates
            .asSequence()
            .filter { it.isUp && !it.isLoopback && !it.isPointToPoint }
            .filter { !isExcludedInterface(it.interfaceName) }
            .filter { isEligibleLanIpv4(it.ipv4Address) }
            .sortedWith(
                compareBy<InterfaceCandidate>(
                    { interfacePriority(it.interfaceName) },
                    { ipRangePriority(it.ipv4Address) },
                    { it.interfaceName.lowercase() },
                    { it.ipv4Address },
                ),
            )
            .map { it.ipv4Address }
            .distinct()
            .toList()
    }

    internal fun isExcludedInterface(name: String): Boolean {
        val lower = name.trim().lowercase()
        if (lower.isEmpty()) return false
        return EXCLUDED_IFACE_PREFIXES.any { prefix ->
            lower == prefix || lower.startsWith(prefix)
        }
    }

    internal fun isEligibleLanIpv4(ip: String): Boolean {
        val octets = parseIpv4Octets(ip) ?: return false
        val a = octets[0]
        val b = octets[1]
        val c = octets[2]

        // 0.0.0.0/8 unspecified
        if (a == 0) return false
        // 127.0.0.0/8 loopback
        if (a == 127) return false
        // 169.254.0.0/16 link-local
        if (a == 169 && b == 254) return false
        // 172.19.0.0/24 Concord TUN interface range
        if (a == 172 && b == 19 && c == 0) return false
        // 100.64.0.0/10 CGNAT / Tailscale
        if (a == 100 && b in 64..127) return false
        // 198.18.0.0/15 Fake-IP / benchmark
        if (a == 198 && (b == 18 || b == 19)) return false
        // 224.0.0.0/4 multicast and 240.0.0.0/4 reserved
        if (a >= 224) return false

        return true
    }

    private fun interfacePriority(name: String): Int {
        val lower = name.trim().lowercase()
        val idx = PREFERRED_LAN_IFACE_PREFIXES.indexOfFirst { lower.startsWith(it) }
        return if (idx >= 0) idx else PREFERRED_LAN_IFACE_PREFIXES.size
    }

    private fun ipRangePriority(ip: String): Int {
        val octets = parseIpv4Octets(ip) ?: return 99
        val a = octets[0]
        val b = octets[1]
        return when {
            a == 192 && b == 168 -> 0
            a == 10 -> 1
            a == 172 && b in 16..31 -> 2
            else -> 3
        }
    }

    private fun parseIpv4Octets(ip: String): IntArray? {
        val parts = ip.trim().split('.')
        if (parts.size != 4) return null
        val out = IntArray(4)
        for (i in 0 until 4) {
            val v = parts[i].toIntOrNull() ?: return null
            if (v !in 0..255) return null
            out[i] = v
        }
        return out
    }
}
