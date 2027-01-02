package io.concordsurge.core.runtime

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.util.Log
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
 * Passes Android's memory signals of the `:core` process on to Concord, whether or not the VPN is
 * running, and lifts the pressure again once the device has recovered. Android only ever reports
 * that memory got short, never that it is fine again.
 */
internal object MemoryPressureMonitor {
    private const val TAG = "MemoryPressure"
    private const val POLL_INTERVAL_MS = 15_000L

    const val NONE = 0
    const val NO_SCRIPTS = 1
    const val NO_BODIES = 2
    const val RELAY = 3

    private val underPressure = MutableStateFlow(false)
    private val deduplicator = PressureLevelDeduplicator(NONE)

    fun onRpcSessionOpened() {
        deduplicator.reset(NONE)
    }

    fun start(context: Context, scope: CoroutineScope) {
        val activityManager = context.getSystemService(ActivityManager::class.java)
        context.registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onConfigurationChanged(newConfig: Configuration) = Unit

            @Deprecated("Deprecated in Java")
            override fun onLowMemory() = raise(RELAY, scope)

            override fun onTrimMemory(level: Int) = raise(levelForTrim(level), scope)
        })
        scope.launch {
            val capturing = CoreRuntime.status
                .map { it.mitmCapture && it.state == VpnRunState.RUNNING }
                .distinctUntilChanged()
            combine(capturing, underPressure) { a, b -> a || b }.collectLatest { watching ->
                val info = ActivityManager.MemoryInfo()
                while (watching) {
                    delay(POLL_INTERVAL_MS)
                    activityManager.getMemoryInfo(info)
                    val level = levelForDevice(info.lowMemory, info.availMem, info.threshold)
                    if (deduplicator.shouldReport(level)) {
                        CoreRuntime.setPressureAsync(level)
                    }
                    if (level >= NO_BODIES) CoreRuntime.releaseMemory()
                    underPressure.value = level != NONE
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
