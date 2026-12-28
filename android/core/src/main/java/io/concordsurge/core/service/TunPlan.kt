package io.concordsurge.core.service

/** Addresses and routes of the TUN. Without IPv6 it gets neither, and Android blocks IPv6 for the apps in it. */
internal data class TunPlan(val addresses: List<Prefix>, val routes: List<Prefix>) {

    data class Prefix(val address: String, val length: Int) {
        override fun toString() = "$address/$length"
    }

    companion object {
        private val IPV4 = Prefix("172.19.0.1", 30)
        private val IPV6 = Prefix("fdfe:dcba:9876::1", 126)

        fun of(ipv6: Boolean): TunPlan = TunPlan(
            addresses = listOfNotNull(IPV4, IPV6.takeIf { ipv6 }),
            routes = listOfNotNull(Prefix("0.0.0.0", 0), Prefix("::", 0).takeIf { ipv6 }),
        )
    }
}
