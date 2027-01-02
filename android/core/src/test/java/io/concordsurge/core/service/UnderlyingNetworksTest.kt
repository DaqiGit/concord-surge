package io.concordsurge.core.service

import io.concordsurge.core.service.UnderlyingNetworks.Info
import io.concordsurge.core.service.UnderlyingNetworks.Transport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnderlyingNetworksTest {

    @Test
    fun fakeConnectedWifiFallsBackSmoothlyToValidatedCellular() {
        val networks = UnderlyingNetworks<String>()

        // Both physical networks tracked concurrently (Android 12+ non-exclusive callback).
        networks.available("wifi", exclusive = false, initialInfo = Info(validated = true, transport = Transport.WIFI))
        networks.available("cell", exclusive = false, initialInfo = Info(validated = true, transport = Transport.CELLULAR))
        assertEquals(listOf("wifi", "cell"), networks.ranked)
        assertEquals("wifi", networks.best)

        // Wi-Fi loses NET_CAPABILITY_VALIDATED (fake-connected / dead upstream): immediately switches to cellular.
        assertTrue(networks.update("wifi", Info(validated = false, transport = Transport.WIFI)))
        assertEquals(listOf("cell", "wifi"), networks.ranked)
        assertEquals("cell", networks.best)

        // Wi-Fi regains internet validation: switches back to Wi-Fi.
        assertTrue(networks.update("wifi", Info(validated = true, transport = Transport.WIFI)))
        assertEquals(listOf("wifi", "cell"), networks.ranked)
        assertEquals("wifi", networks.best)
    }

    @Test
    fun initialCapabilitiesAtAvailableTimePreventTransientFlapping() {
        val networks = UnderlyingNetworks<String>()
        networks.available("cell", exclusive = false, initialInfo = Info(validated = true, transport = Transport.CELLULAR))
        assertEquals("cell", networks.best)

        // Unvalidated Wi-Fi appears with known initial capabilities -> must not displace validated cellular.
        networks.available("wifi", exclusive = false, initialInfo = Info(validated = false, transport = Transport.WIFI))
        assertEquals("cell", networks.best)
        assertEquals(listOf("cell", "wifi"), networks.ranked)

        // Validated Ethernet appears with known initial capabilities -> immediately becomes best.
        networks.available("eth", exclusive = false, initialInfo = Info(validated = true, transport = Transport.ETHERNET))
        assertEquals("eth", networks.best)
        assertEquals(listOf("eth", "cell", "wifi"), networks.ranked)

        // Identical capabilities update reports no order change.
        assertFalse(networks.update("eth", Info(validated = true, transport = Transport.ETHERNET)))
    }

    @Test
    fun bestMeteredStateTracksWifiToCellularTransitions() {
        val networks = UnderlyingNetworks<String>()
        assertFalse(networks.isBestMetered)

        networks.available("wifi", initialInfo = Info(validated = true, transport = Transport.WIFI, metered = false))
        networks.available("5g", initialInfo = Info(validated = true, transport = Transport.CELLULAR, metered = true))
        assertEquals("wifi", networks.best)
        assertFalse(networks.isBestMetered)

        // Wi-Fi drops -> cellular 5G becomes best -> metered flips to true.
        networks.lost("wifi")
        assertEquals("5g", networks.best)
        assertTrue(networks.isBestMetered)

        // Unmetered Wi-Fi returns -> metered flips back to false.
        networks.available("wifi2", initialInfo = Info(validated = true, transport = Transport.WIFI, metered = false))
        assertEquals("wifi2", networks.best)
        assertFalse(networks.isBestMetered)
    }
}
