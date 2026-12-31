package io.concordsurge.core.service

import java.net.Inet6Address
import java.net.InetAddress

/**
 * Tracks the active physical network's routable local IP set and DNS resolver list so that:
 * - Non-routable IPv6 link-local DNS addresses (`fe80::`) are filtered out.
 * - Same-network IP changes (e.g., DHCP lease change or cellular re-dial) trigger `interfaceChanged = true`.
 * - Empty DNS lists on initial `onAvailable` do not wipe Concord's resolvers (`dnsServers = null`).
 * - No-op `onLinkPropertiesChanged` callbacks skip redundant `network.update` RPCs.
 */
internal class NetworkLinkTracker<N : Any> {

    data class UpdateDecision(
        val dnsServers: List<String>?,
        val interfaceChanged: Boolean,
    )

    private var currentNetwork: N? = null
    private var lastLocalIps: Set<String>? = null
    private var lastDnsServers: List<String>? = null

    @Synchronized
    fun onBestNetworkChanged(
        network: N?,
        dnsServers: List<String>,
        localIps: Set<String>,
    ): UpdateDecision? {
        if (network == null) {
            resetLocked()
            return null
        }
        if (network == currentNetwork) return null
        currentNetwork = network
        val effectiveDns = dnsServers.takeIf { it.isNotEmpty() }
        lastLocalIps = localIps.takeIf { it.isNotEmpty() }
        lastDnsServers = effectiveDns
        return UpdateDecision(dnsServers = effectiveDns, interfaceChanged = true)
    }

    @Synchronized
    fun onLinkPropertiesChanged(
        network: N,
        dnsServers: List<String>,
        localIps: Set<String>,
    ): UpdateDecision? {
        if (network != currentNetwork) return null
        val prevIps = lastLocalIps
        val ipChanged = prevIps != null && localIps.isNotEmpty() && localIps != prevIps
        if (localIps.isNotEmpty()) {
            lastLocalIps = localIps
        }

        val effectiveDns = dnsServers.takeIf { it.isNotEmpty() }
        val dnsChanged = effectiveDns != null && effectiveDns != lastDnsServers
        if (effectiveDns != null) {
            lastDnsServers = effectiveDns
        }

        if (!ipChanged && !dnsChanged) return null
        return UpdateDecision(dnsServers = effectiveDns, interfaceChanged = ipChanged)
    }

    @Synchronized
    fun reset() = resetLocked()

    private fun resetLocked() {
        currentNetwork = null
        lastLocalIps = null
        lastDnsServers = null
    }

    companion object {
        /**
         * Formats DNS server addresses into `host:53` / `[ipv6]:53`, filtering out non-routable
         * IPv6 link-local addresses (`fe80::`) and deduplicating while preserving order.
         */
        fun extractRoutableDnsServers(dnsServers: Collection<InetAddress>): List<String> {
            val out = LinkedHashSet<String>(dnsServers.size)
            for (addr in dnsServers) {
                if (addr is Inet6Address && addr.isLinkLocalAddress) continue
                val host = addr.hostAddress?.substringBefore('%')?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                val formatted = if (host.contains(':')) "[$host]:53" else "$host:53"
                out.add(formatted)
            }
            return out.toList()
        }

        /**
         * Extracts non-link-local, non-loopback routable interface IP addresses for detecting
         * same-network IP changes (DHCP renewal, cellular re-dial, IPv6 prefix rotation).
         */
        fun extractRoutableLocalIps(addresses: Collection<InetAddress>): Set<String> {
            val out = LinkedHashSet<String>(addresses.size)
            for (addr in addresses) {
                if (addr.isLinkLocalAddress || addr.isLoopbackAddress || addr.isAnyLocalAddress || addr.isMulticastAddress) {
                    continue
                }
                val host = addr.hostAddress?.substringBefore('%')?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                out.add(host)
            }
            return out
        }
    }
}
