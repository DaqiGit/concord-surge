package io.concordsurge.data

import io.concordsurge.shared.model.CoreStatus
import io.concordsurge.shared.model.VpnRunState

/**
 * Decides what to bring back after `:core` died while the UI lives on.
 *
 * Android unbinds a VPN service as soon as its interface is gone, and then forgets that it was
 * sticky: the process returns for the UI's binding, but without the VPN. This lives in the UI
 * process on purpose. A force stop, an update or a reboot ends that one as well, so none of them
 * can turn the VPN on by itself.
 */
class CoreRecovery(private val now: () -> Long) {

    /** With [giveUp] it is only to be reported that these stopped. */
    data class Plan(val vpn: Boolean, val localProxy: Boolean, val giveUp: Boolean = false)

    private var pending: Plan? = null
    private var lastRecoveryAt: Long? = null

    /** [last] is what the core reported before it was lost. */
    @Synchronized
    fun onLost(last: CoreStatus) {
        val plan = Plan(vpn = last.state.isOn, localProxy = last.localProxy.isOn)
        // A second loss before the reconnect reports nothing running; the first one still counts.
        if (plan.vpn || plan.localProxy) pending = plan
    }

    /** What to start again; null when nothing ran. */
    @Synchronized
    fun onReconnected(): Plan? {
        val plan = pending ?: return null
        pending = null
        val time = now()
        if (lastRecoveryAt?.let { time - it < MIN_INTERVAL_MS } == true) return plan.copy(giveUp = true)
        lastRecoveryAt = time
        return plan
    }

    private val VpnRunState.isOn get() = this == VpnRunState.RUNNING || this == VpnRunState.STARTING

    companion object {
        /** A core that dies again this soon would only keep crashing. */
        const val MIN_INTERVAL_MS = 30_000L
    }
}
