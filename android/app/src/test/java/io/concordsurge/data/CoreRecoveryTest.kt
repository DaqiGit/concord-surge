package io.concordsurge.data

import io.concordsurge.shared.model.CoreStatus
import io.concordsurge.shared.model.VpnRunState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CoreRecoveryTest {
    private var time = 0L
    private val recovery = CoreRecovery { time }
    private val vpnOn = CoreStatus(state = VpnRunState.RUNNING)

    @Test
    fun whatRanBeforeTheCrashComesBackOnce() {
        recovery.onLost(vpnOn)
        recovery.onLost(CoreStatus())
        assertEquals(CoreRecovery.Plan(vpn = true, localProxy = false), recovery.onReconnected())
        assertNull(recovery.onReconnected())
    }

    @Test
    fun theLocalProxyComesBackWithoutTheVpn() {
        recovery.onLost(CoreStatus(localProxy = VpnRunState.RUNNING))
        assertEquals(CoreRecovery.Plan(vpn = false, localProxy = true), recovery.onReconnected())
    }

    @Test
    fun nothingStartsByItselfWhenNothingRan() {
        assertNull(recovery.onReconnected())
        listOf(VpnRunState.STOPPED, VpnRunState.STOPPING, VpnRunState.ERROR).forEach {
            recovery.onLost(CoreStatus(state = it))
            assertNull(recovery.onReconnected())
        }
    }

    @Test
    fun aCoreThatKeepsCrashingIsLeftAlone() {
        recovery.onLost(vpnOn)
        recovery.onReconnected()
        time += CoreRecovery.MIN_INTERVAL_MS - 1
        recovery.onLost(vpnOn)
        assertEquals(CoreRecovery.Plan(vpn = true, localProxy = false, giveUp = true), recovery.onReconnected())

        time += CoreRecovery.MIN_INTERVAL_MS
        recovery.onLost(vpnOn)
        assertEquals(CoreRecovery.Plan(vpn = true, localProxy = false), recovery.onReconnected())
    }
}
