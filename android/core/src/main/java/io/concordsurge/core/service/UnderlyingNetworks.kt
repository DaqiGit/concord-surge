package io.concordsurge.core.service

/**
 * Keeps the physical networks the VPN can run on, best first. Pure logic; [N] is
 * `android.net.Network` in the app.
 */
internal class UnderlyingNetworks<N : Any> {

    enum class Transport { ETHERNET, WIFI, OTHER, CELLULAR }

    data class Info(
        val validated: Boolean = false,
        val transport: Transport = Transport.OTHER,
        val metered: Boolean = false,
    )

    private val known = LinkedHashMap<N, Info>()

    val ranked: List<N>
        @Synchronized get() = known.entries
            .sortedWith(compareByDescending<Map.Entry<N, Info>> { it.value.validated }.thenBy { it.value.transport })
            .map { it.key }

    val best: N?
        get() = ranked.firstOrNull()

    /** Whether the current best physical network is metered (e.g. cellular 5G without `NET_CAPABILITY_NOT_METERED`). */
    val isBestMetered: Boolean
        @Synchronized get() {
            val top = ranked.firstOrNull() ?: return false
            return known[top]?.metered ?: false
        }

    /**
     * [exclusive]: the system only reports its own pick, so a new one replaces the old one.
     * [initialInfo]: optional capabilities already known at `onAvailable` time to prevent transient
     * mis-ranking before `onCapabilitiesChanged` arrives.
     */
    @Synchronized
    fun available(network: N, exclusive: Boolean = false, initialInfo: Info? = null) {
        if (exclusive) known.keys.retainAll { it == network }
        if (initialInfo != null) {
            known[network] = initialInfo
        } else {
            known.getOrPut(network) { Info() }
        }
    }

    /** Returns whether the order changed. Late news about a network already lost is ignored. */
    @Synchronized
    fun update(network: N, info: Info): Boolean {
        if (network !in known) return false
        val before = ranked
        known[network] = info
        return ranked != before
    }

    @Synchronized
    fun lost(network: N) {
        known.remove(network)
    }

    @Synchronized
    fun clear() = known.clear()
}
