package io.concordsurge.data

import io.concordsurge.scripting.host.ConcordPolicyGroupInfo
import io.concordsurge.scripting.host.ConcordSnapshot
import io.concordsurge.shared.model.CoreStatus
import io.concordsurge.shared.model.EngineInfo
import io.concordsurge.shared.model.EngineListener
import io.concordsurge.shared.model.ProxyGroupItem
import io.concordsurge.shared.model.ProxyMode
import io.concordsurge.shared.model.ProxyOverview
import io.concordsurge.shared.model.TrafficSnapshot
import io.concordsurge.shared.model.VpnRunState
import io.concordsurge.ui.OverlayScreen
import io.concordsurge.ui.overlayDepth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AppConcordScriptingHostTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun mapperTranslatesRunningVpnStatusTrafficGroupsAndInternalProxy() {
        val status = CoreStatus(
            state = VpnRunState.RUNNING,
            mode = ProxyMode.RULE,
            profileName = "HongKong-Main.yaml",
            internalProxyPort = 16152,
            engine = EngineInfo(
                state = "running",
                listeners = listOf(EngineListener(name = "mixed", service = "mixed", address = "0.0.0.0:7890")),
            ),
        )
        val traffic = TrafficSnapshot(
            upBps = 12_345L,
            downBps = 678_900L,
            totalUp = 10_485_760L,
            totalDown = 524_288_000L,
        )
        val overview = ProxyOverview(
            groups = listOf(
                ProxyGroupItem(name = "Proxy", type = "select", now = "HK-01", all = listOf("HK-01", "JP-01")),
                ProxyGroupItem(name = "InternalHidden", type = "url-test", now = "HK-01", hidden = true),
            ),
        )

        val snap = ConcordSnapshotMapper.map(status, traffic, overview)
        assertTrue(snap.isRunning)
        assertEquals("HongKong-Main.yaml", snap.activeProfileName)
        assertEquals("rule", snap.outboundMode)
        assertEquals(10_485_760L, snap.uploadBytes)
        assertEquals(524_288_000L, snap.downloadBytes)
        assertEquals(12_345L, snap.uploadRateBps)
        assertEquals(678_900L, snap.downloadRateBps)
        // Prefers internal loopback proxy port over general listeners
        assertEquals("127.0.0.1", snap.httpProxyHost)
        assertEquals(16152, snap.httpProxyPort)
        // Hidden policy groups are excluded
        assertEquals(1, snap.policyGroups.size)
        assertEquals("Proxy", snap.policyGroups[0].name)
        assertEquals("HK-01", snap.policyGroups[0].selected)
        assertEquals(listOf("HK-01", "JP-01"), snap.policyGroups[0].candidates)
    }

    @Test
    fun mapperFallsBackToMixedOrHttpListenerAndNormalizesWildcardBindAddress() {
        val status = CoreStatus(
            state = VpnRunState.STOPPED,
            localProxy = VpnRunState.RUNNING,
            mode = ProxyMode.GLOBAL,
            profileName = "LocalOnly.yaml",
            internalProxyPort = 0,
            engine = EngineInfo(
                state = "running",
                listeners = listOf(
                    EngineListener(name = "http", service = "http", address = "127.0.0.1:8080"),
                    EngineListener(name = "mixed", service = "mixed", address = "0.0.0.0:7890"),
                ),
            ),
        )

        val snap = ConcordSnapshotMapper.map(status, TrafficSnapshot(), ProxyOverview())
        assertTrue(snap.isRunning)
        assertEquals("global", snap.outboundMode)
        assertEquals("127.0.0.1", snap.httpProxyHost)
        assertEquals(7890, snap.httpProxyPort)

        val ipv6Wildcard = ConcordSnapshotMapper.resolveHttpProxyEndpoint(
            internalProxyPort = 0,
            listeners = listOf(EngineListener(name = "mixed", service = "mixed", address = "[::]:6152")),
        )
        assertEquals("127.0.0.1" to 6152, ipv6Wildcard)
    }

    @Test
    fun mapperClearsProxyEndpointAndLiveRatesWhenStopped() {
        val status = CoreStatus(
            state = VpnRunState.STOPPED,
            localProxy = VpnRunState.STOPPED,
            profileName = "Standby.yaml",
            internalProxyPort = 16152,
        )
        val traffic = TrafficSnapshot(upBps = 500L, downBps = 900L, totalUp = 100L, totalDown = 200L)

        val snap = ConcordSnapshotMapper.map(status, traffic, ProxyOverview())
        assertFalse(snap.isRunning)
        assertNull(snap.httpProxyHost)
        assertEquals(0, snap.httpProxyPort)
        assertEquals(0L, snap.uploadRateBps)
        assertEquals(0L, snap.downloadRateBps)
        assertEquals(100L, snap.uploadBytes)
        assertEquals(200L, snap.downloadBytes)
    }

    @Test
    fun diskCachePersistsAndReloadsSummarySnapshotForBackgroundWidgets() {
        val cacheFile = File(tempFolder.newFolder("scripting"), "concord_snapshot.json")
        val cache = ConcordSnapshotDiskCache(cacheFile)
        assertNull(cache.read())

        val expected = ConcordSnapshot(
            isRunning = true,
            activeProfileName = "Work-Profile",
            outboundMode = "rule",
            uploadBytes = 1024L,
            downloadBytes = 8192L,
            policyGroups = listOf(ConcordPolicyGroupInfo(name = "Proxy", selected = "SG-01")),
            httpProxyHost = "127.0.0.1",
            httpProxyPort = 7890,
        )
        cache.write(expected)

        val loaded = cache.read()
        assertEquals(expected, loaded)
    }

    @Test
    fun scriptingOverlayHasSingleLevelNavigationDepth() {
        assertEquals(1, overlayDepth(OverlayScreen.Scripting))
    }
}
