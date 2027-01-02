package io.concordsurge.core.runtime

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.Debug
import android.os.PowerManager
import android.util.Log
import io.concordsurge.shared.model.MemoryBudget
import io.concordsurge.shared.model.VpnRunState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

/**
 * Deduplicates consecutive identical pressure levels so `core.setPressure` RPCs are only emitted
 * on actual transitions.
 */
internal class PressureLevelDeduplicator(initialLevel: Int = MemoryPressureMonitor.NONE) {
    private val lastReported = AtomicInteger(initialLevel.coerceIn(MemoryPressureMonitor.NONE, MemoryPressureMonitor.RELAY))

    /** Returns true only when the clamped [level] differs from the last reported value. */
    fun shouldReport(level: Int): Boolean {
        val clamped = level.coerceIn(MemoryPressureMonitor.NONE, MemoryPressureMonitor.RELAY)
        return lastReported.getAndSet(clamped) != clamped
    }

    fun current(): Int = lastReported.get()

    fun reset(level: Int = MemoryPressureMonitor.NONE) {
        lastReported.set(level.coerceIn(MemoryPressureMonitor.NONE, MemoryPressureMonitor.RELAY))
    }
}

/**
 * Monitors BOTH Android's system memory signals and the `:core` process's own PSS
 * (`Debug.getMemoryInfo().totalPss`), forwarding pressure levels to Concord and triggering
 * memory release/protection across all active engine modes (not only MITM capture).
 *
 * Polling slows down automatically while the screen is off to avoid waking the device unnecessarily.
 */
internal object MemoryPressureMonitor {
    private const val TAG = "MemoryPressure"
    internal const val POLL_INTERVAL_INTERACTIVE_MS = 15_000L
    internal const val POLL_INTERVAL_SCREEN_OFF_MS = 60_000L
    private const val KIB_PER_MIB = 1024

    const val NONE = 0
    const val NO_SCRIPTS = 1
    const val NO_BODIES = 2
    const val RELAY = 3

    data class PssThresholdsKb(
        val softKb: Int,
        val elevatedKb: Int,
        val hardKb: Int,
    )

    private val underPressure = MutableStateFlow(false)
    private val deduplicator = PressureLevelDeduplicator(NONE)

    fun onRpcSessionOpened() {
        deduplicator.reset(NONE)
    }

    fun start(context: Context, scope: CoroutineScope) {
        val activityManager = context.getSystemService(ActivityManager::class.java)
        val powerManager = context.getSystemService(PowerManager::class.java)
        context.registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onConfigurationChanged(newConfig: Configuration) = Unit

            @Deprecated("Deprecated in Java")
            override fun onLowMemory() = raise(RELAY, scope)

            override fun onTrimMemory(level: Int) = raise(levelForTrim(level), scope)
        })
        scope.launch {
            val engineActive = CoreRuntime.status
                .map {
                    it.state == VpnRunState.RUNNING ||
                        it.localProxy == VpnRunState.RUNNING ||
                        it.mitmCapture
                }
                .distinctUntilChanged()
            combine(engineActive, underPressure) { active, pressured -> active || pressured }
                .collectLatest { watching ->
                    val deviceInfo = ActivityManager.MemoryInfo()
                    val processInfo = Debug.MemoryInfo()
                    while (watching) {
                        val interactive = runCatching { powerManager?.isInteractive != false }.getOrDefault(true)
                        delay(pollIntervalMs(interactive))
                        activityManager.getMemoryInfo(deviceInfo)
                        val deviceLevel = levelForDevice(deviceInfo.lowMemory, deviceInfo.availMem, deviceInfo.threshold)
                        val pssKb = runCatching {
                            Debug.getMemoryInfo(processInfo)
                            processInfo.totalPss
                        }.getOrDefault(0)
                        val budget = runCatching { CoreRuntime.settings().memoryBudget }
                            .getOrDefault(MemoryBudget.BALANCED)
                        val pssLevel = levelForProcessPss(pssKb, budget)
                        val effectiveLevel = effectivePressureLevel(deviceLevel, pssLevel)

                        if (deduplicator.shouldReport(effectiveLevel)) {
                            CoreRuntime.setPressureAsync(effectiveLevel)
                        }
                        if (shouldReleaseMemory(effectiveLevel, pssLevel)) {
                            if (pssLevel >= RELAY) {
                                Log.w(
                                    TAG,
                                    "Core PSS (${pssKb / KIB_PER_MIB} MiB) exceeded hard limit for ${budget.name}; enforcing protection",
                                )
                            }
                            CoreRuntime.releaseMemory()
                        }
                        underPressure.value = effectiveLevel != NONE
                    }
                }
        }
    }

    private fun raise(level: Int, scope: CoroutineScope) {
        Log.i(TAG, "Trim request, pressure level $level")
        if (level != NONE) {
            if (deduplicator.shouldReport(level)) {
                CoreRuntime.setPressureAsync(level)
            }
            underPressure.value = true
        }
        scope.launch { CoreRuntime.releaseMemory() }
    }

    internal fun pollIntervalMs(interactive: Boolean): Long =
        if (interactive) POLL_INTERVAL_INTERACTIVE_MS else POLL_INTERVAL_SCREEN_OFF_MS

    /**
     * Computes `:core` process PSS soft / elevated / hard thresholds (in KiB) derived from the
     * user's [MemoryBudget], accounting for Android ART + native `libconcord.so` + GeoDB baseline.
     */
    fun pssThresholdsKb(budget: MemoryBudget): PssThresholdsKb = when (budget) {
        MemoryBudget.MINIMAL -> PssThresholdsKb(
            softKb = 96 * KIB_PER_MIB,
            elevatedKb = 128 * KIB_PER_MIB,
            hardKb = 160 * KIB_PER_MIB,
        )
        MemoryBudget.BALANCED -> PssThresholdsKb(
            softKb = 144 * KIB_PER_MIB,
            elevatedKb = 192 * KIB_PER_MIB,
            hardKb = 240 * KIB_PER_MIB,
        )
        MemoryBudget.CAPTURE -> PssThresholdsKb(
            softKb = 224 * KIB_PER_MIB,
            elevatedKb = 288 * KIB_PER_MIB,
            hardKb = 360 * KIB_PER_MIB,
        )
    }

    /** Maps `:core` process `totalPss` (in KiB) to a Concord pressure level. */
    fun levelForProcessPss(pssKb: Int, budget: MemoryBudget): Int {
        if (pssKb <= 0) return NONE
        val t = pssThresholdsKb(budget)
        return when {
            pssKb >= t.hardKb -> RELAY
            pssKb >= t.elevatedKb -> NO_BODIES
            pssKb >= t.softKb -> NO_SCRIPTS
            else -> NONE
        }
    }

    fun effectivePressureLevel(deviceLevel: Int, pssLevel: Int): Int =
        maxOf(deviceLevel, pssLevel).coerceIn(NONE, RELAY)

    /** Soft PSS breach (`NO_SCRIPTS` or higher) or severe device shortage (`NO_BODIES`+) triggers releaseMemory. */
    fun shouldReleaseMemory(effectiveLevel: Int, pssLevel: Int): Boolean =
        effectiveLevel >= NO_BODIES || pssLevel >= NO_SCRIPTS

    @Suppress("DEPRECATION")
    fun levelForTrim(level: Int): Int = when (level) {
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> NO_SCRIPTS
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
        ComponentCallbacks2.TRIM_MEMORY_MODERATE,
        -> NO_BODIES

        ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
        ComponentCallbacks2.TRIM_MEMORY_COMPLETE,
        -> RELAY

        // UI hidden and "moved to the background list" say nothing about a shortage.
        else -> NONE
    }

    fun levelForDevice(lowMemory: Boolean, availableBytes: Long, thresholdBytes: Long): Int = when {
        lowMemory -> NO_BODIES
        availableBytes < thresholdBytes * 2 -> NO_SCRIPTS
        else -> NONE
    }
}
