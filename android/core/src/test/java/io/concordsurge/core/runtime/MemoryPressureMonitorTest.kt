package io.concordsurge.core.runtime

import android.content.ComponentCallbacks2
import io.concordsurge.shared.model.MemoryBudget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@Suppress("DEPRECATION")
class MemoryPressureMonitorTest {
    @Test
    fun trimLevelsMapToConcordPressure() {
        assertEquals(1, MemoryPressureMonitor.levelForTrim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE))
        assertEquals(2, MemoryPressureMonitor.levelForTrim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW))
        assertEquals(3, MemoryPressureMonitor.levelForTrim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL))
        assertEquals(0, MemoryPressureMonitor.levelForTrim(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
    }

    @Test
    fun recoveredDeviceLiftsThePressure() {
        assertEquals(2, MemoryPressureMonitor.levelForDevice(true, 10, 100))
        assertEquals(1, MemoryPressureMonitor.levelForDevice(false, 150, 100))
        assertEquals(0, MemoryPressureMonitor.levelForDevice(false, 500, 100))
    }

    @Test
    fun processPssThresholdsScaleWithBudgetAndTriggerSoftToHardPressure() {
        val minimal = MemoryPressureMonitor.pssThresholdsKb(MemoryBudget.MINIMAL)
        val balanced = MemoryPressureMonitor.pssThresholdsKb(MemoryBudget.BALANCED)
        val capture = MemoryPressureMonitor.pssThresholdsKb(MemoryBudget.CAPTURE)
        assertTrue(minimal.softKb < balanced.softKb && balanced.softKb < capture.softKb)
        assertTrue(minimal.hardKb < balanced.hardKb && balanced.hardKb < capture.hardKb)

        assertEquals(MemoryPressureMonitor.NONE, MemoryPressureMonitor.levelForProcessPss(minimal.softKb - 1, MemoryBudget.MINIMAL))
        assertEquals(MemoryPressureMonitor.NO_SCRIPTS, MemoryPressureMonitor.levelForProcessPss(minimal.softKb, MemoryBudget.MINIMAL))
        assertEquals(MemoryPressureMonitor.NO_BODIES, MemoryPressureMonitor.levelForProcessPss(minimal.elevatedKb, MemoryBudget.MINIMAL))
        assertEquals(MemoryPressureMonitor.RELAY, MemoryPressureMonitor.levelForProcessPss(minimal.hardKb, MemoryBudget.MINIMAL))

        // Effective pressure takes max of device & core PSS, and soft PSS breach triggers releaseMemory.
        assertEquals(
            MemoryPressureMonitor.NO_SCRIPTS,
            MemoryPressureMonitor.effectivePressureLevel(MemoryPressureMonitor.NONE, MemoryPressureMonitor.NO_SCRIPTS),
        )
        assertTrue(MemoryPressureMonitor.shouldReleaseMemory(MemoryPressureMonitor.NO_SCRIPTS, MemoryPressureMonitor.NO_SCRIPTS))
        assertFalse(MemoryPressureMonitor.shouldReleaseMemory(MemoryPressureMonitor.NO_SCRIPTS, MemoryPressureMonitor.NONE))
        assertTrue(MemoryPressureMonitor.shouldReleaseMemory(MemoryPressureMonitor.NO_BODIES, MemoryPressureMonitor.NONE))

        // Polling slows down while screen is off.
        assertTrue(MemoryPressureMonitor.pollIntervalMs(interactive = false) > MemoryPressureMonitor.pollIntervalMs(interactive = true))
    }
}
