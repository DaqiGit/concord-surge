package io.concordsurge.ui

import androidx.compose.ui.graphics.Color
import io.concordsurge.data.ModuleIconCache
import io.concordsurge.shared.model.ProxyGroupItem
import io.concordsurge.ui.mitm.caDisplayName
import io.concordsurge.ui.mitm.parseModuleHexColor
import io.concordsurge.ui.proxies.finalTarget
import io.concordsurge.ui.proxies.leadsThroughProxy
import io.concordsurge.ui.proxies.splitLeadingEmoji
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SurgePagesTest {
    private fun groups(vararg items: ProxyGroupItem) = items.associateBy { it.name }

    @Test
    fun aGroupIsFollowedToTheNodeItEndsAt() {
        val all = groups(
            ProxyGroupItem("Proxy", now = "Auto"),
            ProxyGroupItem("Auto", now = "hk"),
            ProxyGroupItem("Home", now = "China"),
            ProxyGroupItem("China", now = "DIRECT"),
            ProxyGroupItem("Ads", now = "REJECT-DROP"),
        )
        assertEquals("hk", finalTarget(all.getValue("Proxy"), all))
        assertTrue(leadsThroughProxy(all.getValue("Proxy"), all))
        assertFalse(leadsThroughProxy(all.getValue("Home"), all))
        assertTrue(leadsThroughProxy(all.getValue("Ads"), all))
    }

    @Test
    fun aCircleOrMissingSelectionEnds() {
        val all = groups(ProxyGroupItem("A", now = "B"), ProxyGroupItem("B", now = "A"), ProxyGroupItem("C"))
        assertEquals("", finalTarget(all.getValue("A"), all))
        assertFalse(leadsThroughProxy(all.getValue("A"), all))
        assertFalse(leadsThroughProxy(all.getValue("C"), all))
        assertTrue(leadsThroughProxy(ProxyGroupItem("LB", type = "LoadBalance"), all))
    }

    @Test
    fun aLeadingEmojiBecomesTheIcon() {
        assertEquals("🇭🇰" to "香港", splitLeadingEmoji("🇭🇰 香港"))
        assertEquals("🚀" to "节点选择", splitLeadingEmoji("🚀 节点选择"))
        assertEquals("♻️" to "自动", splitLeadingEmoji("♻️自动"))
        assertEquals("👨‍💻" to "Dev", splitLeadingEmoji("👨‍💻 Dev"))
        assertEquals("🐟" to "🐟", splitLeadingEmoji("🐟"))
        assertEquals(null to "Proxy 🚀", splitLeadingEmoji("Proxy 🚀"))
        assertEquals(null to "", splitLeadingEmoji(""))
    }

    @Test
    fun theKindOfKeyIsReadFromTheCertificate() {
        assertEquals("ConcordSurge Generated CA 2A01ABE9 (ECDSA P-256)", caDisplayName("2a:01:ab:e9:ff", EC_PEM))
        assertEquals("ConcordSurge Generated CA 2A01ABE9", caDisplayName("2a01abe9ff", null))
        assertEquals("ConcordSurge Generated CA", caDisplayName(null, "not a certificate"))
    }

    @Test
    fun moduleIconHexColorsAndDownscalingAreHandledCleanly() {
        assertEquals(Color(0xFFFF3B30), parseModuleHexColor("#FF3B30"))
        assertEquals(Color(0xFFFF00AA), parseModuleHexColor("#f0a"))
        assertEquals(Color(0x80007AFF), parseModuleHexColor("0x80007AFF"))
        assertNull(parseModuleHexColor("purple"))
        assertNull(parseModuleHexColor(""))

        assertEquals(4, ModuleIconCache.computeSampleSize(1024, 1024, 144))
        assertEquals(1, ModuleIconCache.computeSampleSize(96, 96, 144))
        assertEquals(144 to 72, ModuleIconCache.scaledDimensions(400, 200, 144))
        assertEquals(64 to 64, ModuleIconCache.scaledDimensions(64, 64, 144))
    }

    private companion object {
        /** Made for this test, its key was thrown away. */
        val EC_PEM = """
            -----BEGIN CERTIFICATE-----
            MIIBbTCCAROgAwIBAgIUMZabOKFC21PubYd5EtivM2k4OjUwCgYIKoZIzj0EAwIw
            DDEKMAgGA1UEAwwBdDAeFw0yNjEyMjkxMDQ0MjdaFw0zNjEyMjYxMDQ0MjdaMAwx
            CjAIBgNVBAMMAXQwWTATBgcqhkjOPQIBBggqhkjOPQMBBwNCAAQ6cTdf0AMSyMid
            5sQjqdU2/vUTiCqSpUu/u8js8Hu2D/6A2DyJ5WNzlkbbfAuRH5zZCpkpftc9hNPa
            VWYYz00Zo1MwUTAdBgNVHQ4EFgQUF5FoBf9Yoz2icLZXyv/lA0GGAQowHwYDVR0j
            BBgwFoAUF5FoBf9Yoz2icLZXyv/lA0GGAQowDwYDVR0TAQH/BAUwAwEB/zAKBggq
            hkjOPQQDAgNIADBFAiEAzTI8fQRW3+3QkU5Y8lr0R0MU939lu1BOrJ17iAyJG2EC
            IA4tRXILzOagRm4HnL8cywzKyCUHDMwmNg5JUCX8KjI4
            -----END CERTIFICATE-----
        """.trimIndent()
    }
}
