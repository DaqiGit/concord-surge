package io.concordsurge.core.service

/**
 * Decides when to proactively flush stale/half-open connections after waking from Android Deep
 * Doze, Light Doze (API 33+), or prolonged screen-off sleep (>= 2 minutes by default), while
 * avoiding disrupting live connections on brief screen-off cycles or firing back-to-back recoveries.
 */
internal class WakeRecoveryPolicy(
    private val longSleepThresholdMs: Long = DEFAULT_LONG_SLEEP_THRESHOLD_MS,
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
) {
    private var screenOffAtMs: Long? = null
    private var inDoze: Boolean = false
    private var inLightDoze: Boolean = false
    private var lastRecoveryAtMs: Long = Long.MIN_VALUE

    @Synchronized
    fun reset(
        isInteractive: Boolean,
        isDeviceIdle: Boolean,
        nowMs: Long,
        isDeviceLightIdle: Boolean = false,
    ) {
        screenOffAtMs = if (isInteractive) null else nowMs
        inDoze = isDeviceIdle
        inLightDoze = isDeviceLightIdle
        lastRecoveryAtMs = Long.MIN_VALUE
    }

    @Synchronized
    fun onScreenOff(nowMs: Long) {
        if (screenOffAtMs == null) {
            screenOffAtMs = nowMs
        }
    }

    /**
     * Returns `true` only if the screen remained off for at least [longSleepThresholdMs]
     * and [cooldownMs] has elapsed since the previous wake recovery.
     */
    @Synchronized
    fun onScreenOn(nowMs: Long): Boolean {
        val offAt = screenOffAtMs
        screenOffAtMs = null
        if (offAt == null) return false
        val sleptMs = nowMs - offAt
        if (sleptMs < longSleepThresholdMs) return false
        return tryConsumeCooldown(nowMs)
    }

    /**
     * Returns `true` only on a transition out of Deep Doze (`inDoze: true -> false`) once
     * [cooldownMs] has elapsed since the previous wake recovery.
     */
    @Synchronized
    fun onDeviceIdleChanged(isDeviceIdle: Boolean, nowMs: Long): Boolean {
        val wasInDoze = inDoze
        inDoze = isDeviceIdle
        if (wasInDoze && !isDeviceIdle) {
            return tryConsumeCooldown(nowMs)
        }
        return false
    }

    /**
     * Returns `true` only on a transition out of Light Doze (`inLightDoze: true -> false`, API 33+)
     * once [cooldownMs] has elapsed since the previous wake recovery.
     */
    @Synchronized
    fun onDeviceLightIdleChanged(isDeviceLightIdle: Boolean, nowMs: Long): Boolean {
        val wasInLightDoze = inLightDoze
        inLightDoze = isDeviceLightIdle
        if (wasInLightDoze && !isDeviceLightIdle) {
            return tryConsumeCooldown(nowMs)
        }
        return false
    }

    private fun tryConsumeCooldown(nowMs: Long): Boolean {
        if (lastRecoveryAtMs != Long.MIN_VALUE && (nowMs - lastRecoveryAtMs) < cooldownMs) {
            return false
        }
        lastRecoveryAtMs = nowMs
        return true
    }

    companion object {
        /** 2 minutes: catches carrier/router NAT idle timeouts (commonly 90–180s). */
        const val DEFAULT_LONG_SLEEP_THRESHOLD_MS = 120_000L
        const val DEFAULT_COOLDOWN_MS = 30_000L
    }
}
