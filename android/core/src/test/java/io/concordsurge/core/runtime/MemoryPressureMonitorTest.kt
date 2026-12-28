package io.concordsurge.core.runtime

import android.content.ComponentCallbacks2
import org.junit.Assert.assertEquals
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
}
