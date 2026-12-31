package io.concordsurge.core.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeRecoveryPolicyTest {

    @Test
    fun shortScreenOffNeverTriggersWakeRecovery() {
        val policy = WakeRecoveryPolicy(longSleepThresholdMs = 300_000L, cooldownMs = 30_000L)
        policy.reset(isInteractive = true, isDeviceIdle = false, nowMs = 1_000L)

        // 10 seconds off -> must NOT trigger
        policy.onScreenOff(10_000L)
        assertFalse(policy.onScreenOn(20_000L))

        // 4m 59.999s off -> must NOT trigger
        policy.onScreenOff(100_000L)
        assertFalse(policy.onScreenOn(100_000L + 299_999L))

        // Spurious screen on without prior screen off -> must NOT trigger
        assertFalse(policy.onScreenOn(500_000L))
    }

    @Test
    fun prolongedScreenOffTriggersOnceAndRespectsCooldown() {
        val policy = WakeRecoveryPolicy(longSleepThresholdMs = 300_000L, cooldownMs = 30_000L)
        policy.reset(isInteractive = true, isDeviceIdle = false, nowMs = 0L)

        // Exactly 5 minutes off -> triggers
        policy.onScreenOff(10_000L)
        assertTrue(policy.onScreenOn(310_000L))

        // Duplicate screen-on without screen-off -> false
        assertFalse(policy.onScreenOn(315_000L))

        // Another long sleep well after cooldown -> triggers again
        policy.onScreenOff(400_000L)
        assertTrue(policy.onScreenOn(1_000_000L))
    }

    @Test
    fun dozeExitTriggersRecoveryAndDeduplicatesSimultaneousScreenOn() {
        val policy = WakeRecoveryPolicy(longSleepThresholdMs = 300_000L, cooldownMs = 30_000L)
        policy.reset(isInteractive = true, isDeviceIdle = false, nowMs = 0L)

        // Screen turns off, device enters Doze
        policy.onScreenOff(10_000L)
        assertFalse("Entering Doze must not flush", policy.onDeviceIdleChanged(isDeviceIdle = true, nowMs = 120_000L))
        // Repeated idle=true -> no-op
        assertFalse(policy.onDeviceIdleChanged(isDeviceIdle = true, nowMs = 200_000L))

        // User wakes device 10 minutes later: Doze exits, then SCREEN_ON arrives 200ms later.
        assertTrue("Exiting Doze must trigger recovery", policy.onDeviceIdleChanged(isDeviceIdle = false, nowMs = 610_000L))
        assertFalse("Simultaneous SCREEN_ON inside 30s cooldown must be deduplicated", policy.onScreenOn(610_200L))

        // Spurious idle=false when already not in Doze -> false
        assertFalse(policy.onDeviceIdleChanged(isDeviceIdle = false, nowMs = 700_000L))

        // Next Doze cycle after cooldown -> triggers again
        assertFalse(policy.onDeviceIdleChanged(isDeviceIdle = true, nowMs = 710_000L))
        assertTrue(policy.onDeviceIdleChanged(isDeviceIdle = false, nowMs = 750_000L))
    }

    @Test
    fun screenOnInsideCooldownAfterDozeExitDoesNotDoubleFlush() {
        val policy = WakeRecoveryPolicy(longSleepThresholdMs = 300_000L, cooldownMs = 30_000L)
        policy.reset(isInteractive = false, isDeviceIdle = true, nowMs = 0L)

        // Exiting Doze right after long sleep with reverse event ordering: SCREEN_ON first, then Doze exit.
        assertTrue(policy.onScreenOn(400_000L))
        assertFalse(policy.onDeviceIdleChanged(isDeviceIdle = false, nowMs = 400_500L))
    }
}
