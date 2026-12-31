package io.concordsurge.data

import io.concordsurge.isCoreProcessName
import io.concordsurge.parseCmdlineProcessName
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
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicLong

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

    @Test
    fun coreProcessDetectionSkipsCoreAndAllowsMainProcess() {
        assertTrue(isCoreProcessName("io.concordsurge:core"))
        assertTrue(isCoreProcessName("  io.concordsurge:core  "))
        assertFalse(isCoreProcessName("io.concordsurge"))
        assertFalse(isCoreProcessName("io.concordsurge:core2"))
        assertFalse(isCoreProcessName(""))
        assertFalse(isCoreProcessName(null))

        val coreCmdline = "io.concordsurge:core\u0000ignored".toByteArray(Charsets.UTF_8)
        val mainCmdline = "io.concordsurge\u0000\u0000".toByteArray(Charsets.UTF_8)
        assertTrue(isCoreProcessName(parseCmdlineProcessName(coreCmdline)))
        assertFalse(isCoreProcessName(parseCmdlineProcessName(mainCmdline)))
        assertNull(parseCmdlineProcessName(ByteArray(0)))
    }

    @Test
    fun liveCoordinatorPersistsAsynchronouslyCoalescesWritesAndReusesMappedGroups() {
        val cacheFile = File(tempFolder.newFolder("coord"), "concord_snapshot.json")
        val diskCache = ConcordSnapshotDiskCache(cacheFile)
        val queuedTasks = mutableListOf<Runnable>()
        val manualExecutor = Executor { task -> queuedTasks += task }
        val clock = AtomicLong(1_000L)

        val coordinator = SnapshotLiveStateCoordinator(
            diskCache = diskCache,
            persistExecutor = manualExecutor,
            nowMs = { clock.get() },
            persistThrottleMs = 15_000L,
        )

        val sharedGroups = listOf(
            ProxyGroupItem(name = "Proxy", type = "select", now = "HK-01", all = listOf("HK-01", "JP-01")),
            ProxyGroupItem(name = "Hidden", type = "select", now = "DIRECT", hidden = true),
        )
        val overview = ProxyOverview(groups = sharedGroups)
        val status1 = CoreStatus(state = VpnRunState.RUNNING, mode = ProxyMode.RULE, profileName = "Alpha")
        val status2 = CoreStatus(state = VpnRunState.RUNNING, mode = ProxyMode.GLOBAL, profileName = "Beta")

        // First call schedules background disk write without writing synchronously on caller thread
        val snap1 = coordinator.updateLive(status1, TrafficSnapshot(totalDown = 100L), overview)
        assertFalse("Disk write must not happen synchronously on caller thread", cacheFile.exists())
        assertEquals(1, queuedTasks.size)

        // Second rapid call with same groups reference reuses mapped policyGroups and coalesces into pending write
        clock.set(2_000L)
        val snap2 = coordinator.updateLive(status2, TrafficSnapshot(totalDown = 200L), overview)
        assertSame("Unchanged ProxyOverview.groups reference must reuse mapped list", snap1.policyGroups, snap2.policyGroups)
        assertEquals(1, queuedTasks.size)

        // Drain async executor -> writes latest coalesced snapshot ("Beta")
        queuedTasks.removeAt(0).run()
        val persisted = diskCache.read()
        assertEquals("Beta", persisted?.activeProfileName)
        assertEquals("global", persisted?.outboundMode)
        assertEquals(200L, persisted?.downloadBytes)

        // 1 Hz traffic tick inside 15s throttle window does NOT schedule another disk write
        clock.set(5_000L)
        val snap3 = coordinator.updateLive(status2, TrafficSnapshot(totalDown = 350L), overview)
        assertSame(snap2.policyGroups, snap3.policyGroups)
        assertTrue("Throttled traffic tick should not schedule disk write", queuedTasks.isEmpty())

        // After 15s throttle window with a new groups list instance -> remaps & schedules async write
        clock.set(18_000L)
        val updatedGroups = listOf(
            ProxyGroupItem(name = "Proxy", type = "select", now = "JP-01", all = listOf("HK-01", "JP-01")),
        )
        val snap4 = coordinator.updateLive(status2, TrafficSnapshot(totalDown = 500L), ProxyOverview(groups = updatedGroups))
        assertNotSame(snap3.policyGroups, snap4.policyGroups)
        assertEquals("JP-01", snap4.policyGroups.single().selected)
        assertEquals(1, queuedTasks.size)
        queuedTasks.removeAt(0).run()
        assertEquals("JP-01", diskCache.read()?.policyGroups?.single()?.selected)
    }
}
