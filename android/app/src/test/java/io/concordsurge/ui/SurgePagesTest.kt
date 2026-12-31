package io.concordsurge.ui

import androidx.compose.ui.graphics.Color
import io.concordsurge.DockTabs
import io.concordsurge.data.HomeCardId
import io.concordsurge.data.HomeCardLayout
import io.concordsurge.data.ModuleIconCache
import io.concordsurge.data.clearObservabilityHistoryWith
import io.concordsurge.shared.model.CONTROLLER_ANY_ADDRESS
import io.concordsurge.shared.model.CONTROLLER_LOOPBACK_ADDRESS
import io.concordsurge.shared.model.ControllerConfig
import io.concordsurge.shared.model.ControllerNetworkAddress
import io.concordsurge.shared.model.ControllerState
import io.concordsurge.shared.model.ControllerStatus
import io.concordsurge.shared.model.CoreSettings
import io.concordsurge.shared.model.EngineFault
import io.concordsurge.shared.model.EngineInfo
import io.concordsurge.shared.model.EngineListener
import io.concordsurge.shared.model.MemoryBudget
import io.concordsurge.shared.model.PerAppConfig
import io.concordsurge.shared.model.PerAppMode
import io.concordsurge.shared.model.ProfileItem
import io.concordsurge.shared.model.ProxyGroupItem
import io.concordsurge.shared.model.ProxyNodeItem
import io.concordsurge.shared.model.ProxyOverview
import io.concordsurge.shared.model.formatControllerHostForUrl
import io.concordsurge.ui.mitm.caDisplayName
import io.concordsurge.ui.mitm.parseModuleHexColor
import io.concordsurge.ui.proxies.finalTarget
import io.concordsurge.ui.proxies.leadsThroughProxy
import io.concordsurge.ui.proxies.splitLeadingEmoji
import io.concordsurge.ui.rules.formatRuleForDisplay
import io.concordsurge.ui.settings.formatLocalInterfaceLabel
import io.concordsurge.ui.settings.resolveControllerEndpoints
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

    @Test
    fun rulePreviewFormatsCommasWithoutSplittingPolicyWords() {
        val raw = "DOMAIN,v26-reading-video.qznovelvod.com,REJECT-DROP"
        val display = formatRuleForDisplay(raw)
        assertTrue(display.contains(",\u200B"))
        assertTrue(display.endsWith("REJECT\u2011DROP"))
        assertEquals(raw, display.replace("\u200B", "").replace('\u2011', '-'))

        val ipRule = "IP-CIDR6,fd7a:115c:a1e0::52b:c41/128,DIRECT,no-resolve"
        val ipDisplay = formatRuleForDisplay(ipRule)
        assertTrue(ipDisplay.endsWith("no\u2011resolve"))
        assertEquals(ipRule, ipDisplay.replace("\u200B", "").replace('\u2011', '-'))
    }

    @Test
    fun controllerEndpointsHandleIpv6LabelsAndFallbackSafely() {
        assertEquals("[fd7a:115c:a1e0::52b:c41]", formatControllerHostForUrl("fd7a:115c:a1e0::52b:c41"))
        assertEquals("[fd7a:115c:a1e0::52b:c41]", formatControllerHostForUrl("[fd7a:115c:a1e0::52b:c41]"))
        assertEquals("100.90.12.64", formatControllerHostForUrl("100.90.12.64"))

        assertEquals("Wi-Fi · wlan0", formatLocalInterfaceLabel(ControllerNetworkAddress("192.168.1.5", "wlan0", "wifi")))
        assertEquals("其他网络 · bridge0", formatLocalInterfaceLabel(ControllerNetworkAddress("10.82.29.37", "bridge0", "other")))
        assertEquals("局域网地址", formatLocalInterfaceLabel(ControllerNetworkAddress("10.82.29.37", "", "other")))

        val lanConfig = ControllerConfig(enabled = true, bindAddress = CONTROLLER_ANY_ADDRESS, port = 19091)
        val exposedStatus = ControllerStatus(
            running = true,
            tailscaleIps = listOf("100.90.12.64", "fd7a:115c:a1e0::52b:c41"),
            tailscaleControllerExposed = true,
            localIps = listOf("192.168.1.5", "10.82.29.37"),
            localInterfaces = listOf(
                ControllerNetworkAddress("192.168.1.5", "wlan0", "wifi"),
                ControllerNetworkAddress("10.82.29.37", "rmnet_data0", "cellular"),
            ),
        )
        // Exposed Tailscale IPv4 is selected by default
        val defaultRes = resolveControllerEndpoints(lanConfig, exposedStatus, preferredHost = null)
        assertEquals("100.90.12.64", defaultRes.active?.host)
        assertNull(defaultRes.fallbackNotice)

        // When Tailscale exposure is turned off while a Tailscale IP was selected, fall back to Wi-Fi with explicit notice
        val unexposedStatus = exposedStatus.copy(tailscaleControllerExposed = false)
        val fallbackRes = resolveControllerEndpoints(lanConfig, unexposedStatus, preferredHost = "100.90.12.64")
        assertEquals("192.168.1.5", fallbackRes.active?.host)
        assertNotNull(fallbackRes.fallbackNotice)
        assertTrue(fallbackRes.candidates.first { it.host == "100.90.12.64" }.badge == "未放行")
        assertFalse(fallbackRes.candidates.first { it.host == "100.90.12.64" }.selectable)

        // When previously selected LAN IP vanishes, fall back to remaining valid host with notice
        val vanishedRes = resolveControllerEndpoints(lanConfig, unexposedStatus, preferredHost = "192.168.1.99")
        assertEquals("192.168.1.5", vanishedRes.active?.host)
        assertNotNull(vanishedRes.fallbackNotice)

        // Loopback mode collapses to single loopback candidate
        val loopbackConfig = ControllerConfig(enabled = true, bindAddress = CONTROLLER_LOOPBACK_ADDRESS, port = 19091)
        val loopRes = resolveControllerEndpoints(loopbackConfig, exposedStatus, preferredHost = "100.90.12.64")
        assertEquals(1, loopRes.candidates.size)
        assertEquals(CONTROLLER_LOOPBACK_ADDRESS, loopRes.active?.host)
        assertNull(loopRes.fallbackNotice)
    }

    @Test
    fun configureMitmStatusDistinguishesAllFourStates() {
        assertEquals(ConfigureMitmStatus.CAPTURING, resolveConfigureMitmStatus(capturing = true, mitmEnabled = false, mitmTrusted = false))
        assertEquals(ConfigureMitmStatus.CAPTURING, resolveConfigureMitmStatus(capturing = true, mitmEnabled = true, mitmTrusted = true))
        assertEquals(ConfigureMitmStatus.DISABLED, resolveConfigureMitmStatus(capturing = false, mitmEnabled = false, mitmTrusted = true))
        assertEquals(ConfigureMitmStatus.UNTRUSTED, resolveConfigureMitmStatus(capturing = false, mitmEnabled = true, mitmTrusted = false))
        assertEquals(ConfigureMitmStatus.ENABLED, resolveConfigureMitmStatus(capturing = false, mitmEnabled = true, mitmTrusted = true))
    }

    @Test
    fun extractRunningLocalAddressAndPortSharePreferredListenerWithoutNonProxyFallback() {
        assertEquals("", extractRunningLocalAddress(emptyList()))
        assertEquals("", extractRunningLocalPort(emptyList()))

        val dnsOnly = listOf(EngineListener("dns", "127.0.0.1:5353"))
        assertEquals("", extractRunningLocalAddress(dnsOnly))
        assertEquals("", extractRunningLocalPort(dnsOnly))

        val mixedWithOthers = listOf(
            EngineListener("dns", "127.0.0.1:5353"),
            EngineListener("http", "127.0.0.1:8080"),
            EngineListener("mixed", "[::]:7890"),
        )
        assertEquals("[::]:7890", extractRunningLocalAddress(mixedWithOthers))
        assertEquals("7890", extractRunningLocalPort(mixedWithOthers))

        val socksOnly = listOf(EngineListener("socks", "127.0.0.1:1080"))
        assertEquals("127.0.0.1:1080", extractRunningLocalAddress(socksOnly))
        assertEquals("1080", extractRunningLocalPort(socksOnly))

        assertEquals("", extractRunningLocalPort(listOf(EngineListener("mixed", "127.0.0.1:0"))))
    }

    @Test
    fun resolveDisplayedLocalListenersAvoidsDuplicateAndKeepsNonSubtitleEntries() {
        val mixed = EngineListener("mixed", "127.0.0.1:7890")
        val socks = EngineListener("socks", "[fd7a:115c:a1e0::52b:c41]:1080")
        val dns = EngineListener("dns", "127.0.0.1:5353")
        val named = EngineListener("listener", "[::]:8443", name = "corp-in")

        // 未运行
        assertEquals(
            emptyList<EngineListener>(),
            resolveDisplayedLocalListeners(engineRunning = false, listeners = listOf(mixed), localProxyRunning = true),
        )
        assertEquals(
            emptyList<EngineListener>(),
            resolveDisplayedLocalListeners(engineRunning = false, listeners = listOf(mixed, socks), localProxyRunning = false),
        )

        // 空列表
        assertEquals(
            emptyList<EngineListener>(),
            resolveDisplayedLocalListeners(engineRunning = true, listeners = emptyList(), localProxyRunning = true),
        )
        assertEquals(
            emptyList<EngineListener>(),
            resolveDisplayedLocalListeners(engineRunning = true, listeners = emptyList(), localProxyRunning = false),
        )

        // 仅一个且已显示（副标题已显示正在监听该地址）
        assertEquals(
            emptyList<EngineListener>(),
            resolveDisplayedLocalListeners(engineRunning = true, listeners = listOf(mixed), localProxyRunning = true),
        )
        assertEquals(
            emptyList<EngineListener>(),
            resolveDisplayedLocalListeners(engineRunning = true, listeners = listOf(named), localProxyRunning = true),
        )
        // 仅一个但本地代理开关未开（例如仅 VPN 运行，副标题未显示监听地址）时仍应列出
        assertEquals(
            listOf(mixed),
            resolveDisplayedLocalListeners(engineRunning = true, listeners = listOf(mixed), localProxyRunning = false),
        )

        // 多个
        val multiple = listOf(mixed, socks, dns)
        assertEquals(
            multiple,
            resolveDisplayedLocalListeners(engineRunning = true, listeners = multiple, localProxyRunning = true),
        )
        assertEquals(
            multiple,
            resolveDisplayedLocalListeners(engineRunning = true, listeners = multiple, localProxyRunning = false),
        )

        // 只有 dns（副标题不会把 dns 当作代理端口显示）
        assertEquals(
            listOf(dns),
            resolveDisplayedLocalListeners(engineRunning = true, listeners = listOf(dns), localProxyRunning = true),
        )
        assertEquals(
            listOf(dns),
            resolveDisplayedLocalListeners(engineRunning = true, listeners = listOf(dns), localProxyRunning = false),
        )

        assertEquals("mixed", engineListenerLabel(mixed))
        assertEquals("corp-in", engineListenerLabel(named))

        assertEquals(
            "核心运行中，配置没有打开本地端口",
            resolveLocalAccessFooter(EngineInfo(state = "running")),
        )
        assertNull(resolveLocalAccessFooter(EngineInfo(state = "stopped")))
        assertNull(resolveLocalAccessFooter(EngineInfo(state = "running", listeners = listOf(mixed))))
        assertNull(
            resolveLocalAccessFooter(
                EngineInfo(state = "running", faults = listOf(EngineFault(service = "mixed", address = "127.0.0.1:7890"))),
            ),
        )
    }

    @Test
    fun configureProxySummaryPrefersActiveProfileOverStaleProxyOverview() {
        val staleOverview = ProxyOverview(
            groups = listOf(ProxyGroupItem("Proxy"), ProxyGroupItem("Hidden", hidden = true)),
            nodes = listOf(ProxyNodeItem("OldNode")),
        )
        val freshProfile = ProfileItem(
            id = "p2",
            name = "Fresh",
            proxyCount = 12,
            groupCount = 4,
            active = true,
        )

        val preferred = resolveConfigureProxySummary(
            activeProfile = freshProfile,
            proxyOverview = staleOverview,
            proxiesLoaded = true,
        )
        assertEquals("12 节点 · 4 组", preferred.value)
        assertNull(preferred.parseError)

        val brokenProfile = freshProfile.copy(yamlParseError = "bad yaml")
        val errored = resolveConfigureProxySummary(
            activeProfile = brokenProfile,
            proxyOverview = staleOverview,
            proxiesLoaded = true,
        )
        assertEquals("", errored.value)
        assertEquals("bad yaml", errored.parseError)

        val fallback = resolveConfigureProxySummary(
            activeProfile = null,
            proxyOverview = staleOverview,
            proxiesLoaded = true,
        )
        assertEquals("1 节点 · 1 组", fallback.value)
        assertNull(fallback.parseError)

        val empty = resolveConfigureProxySummary(
            activeProfile = null,
            proxyOverview = staleOverview,
            proxiesLoaded = false,
        )
        assertEquals("", empty.value)
        assertNull(empty.parseError)
    }

    @Test
    fun perAppLabelHandlesNullAllAndSelectedModes() {
        assertEquals("", perAppLabel(null))
        assertEquals("全部应用", perAppLabel(PerAppConfig(mode = PerAppMode.ALL, packages = listOf("a"))))
        assertEquals(
            "绕过所选 2 个",
            perAppLabel(PerAppConfig(mode = PerAppMode.BYPASS_SELECTED, packages = listOf("a", "b"))),
        )
        assertEquals("仅代理所选 0 个", perAppLabel(PerAppConfig(mode = PerAppMode.ONLY_SELECTED)))
    }

    @Test
    fun moreScreenFormattersHandleNullAndLiveStatesSafely() {
        assertEquals("", controllerStatusLabel(null))
        assertEquals(
            "未开启",
            controllerStatusLabel(ControllerState(ControllerConfig(enabled = false, port = 19091), ControllerStatus(running = false))),
        )
        assertEquals(
            "已开启",
            controllerStatusLabel(ControllerState(ControllerConfig(enabled = true, port = 19091), ControllerStatus(running = false))),
        )
        assertEquals(
            "运行中 :19091",
            controllerStatusLabel(ControllerState(ControllerConfig(enabled = true, port = 19091), ControllerStatus(running = true))),
        )

        assertEquals("", memoryBudgetLabel(null))
        assertEquals("抓包增强 128 MB", memoryBudgetLabel(CoreSettings(memoryBudget = MemoryBudget.CAPTURE)))

        assertEquals("", historyLimitsLabel(null))
        assertEquals("请求 1000 · DNS 200", historyLimitsLabel(CoreSettings(maxRequests = 1000, maxDns = 200)))

        assertEquals("当前已开启，VPN 运行时修改会重建连接。", ipv6SheetFooter(ipv6Active = true))
        assertEquals("当前已关闭，VPN 运行时修改会重建连接。", ipv6SheetFooter(ipv6Active = false))
    }

    @Test
    fun overlayDepthTracksReturnStackAccurately() {
        assertEquals(0, overlayDepth(OverlayScreen.None))
        assertEquals(1, overlayDepth(OverlayScreen.Logs))
        assertEquals(1, overlayDepth(OverlayScreen.ControllerSettings(returnTo = OverlayScreen.None)))
        assertEquals(1, overlayDepth(OverlayScreen.AppUpdate(returnTo = OverlayScreen.None)))
        assertEquals(1, overlayDepth(OverlayScreen.Tailscale(returnTo = OverlayScreen.None)))
        assertEquals(2, overlayDepth(OverlayScreen.Tailscale(returnTo = OverlayScreen.ControllerSettings(OverlayScreen.None))))
        assertEquals(2, overlayDepth(OverlayScreen.ControllerSettings(returnTo = OverlayScreen.Tailscale(OverlayScreen.None))))
        assertEquals(2, overlayDepth(OverlayScreen.NodeEditor("hk", returnTo = OverlayScreen.ProxyConfig)))
        assertEquals(2, overlayDepth(OverlayScreen.RequestDetail(1L, returnTo = OverlayScreen.Requests)))
        assertEquals(3, overlayDepth(OverlayScreen.ExchangeDetail(9L, returnTo = OverlayScreen.RequestDetail(1L, OverlayScreen.Requests))))
    }

    @Test
    fun updateHomeCardLayoutStateResetsStaleCandidateAcrossCasRetries() {
        val targetLayout = HomeCardLayout.Default.setVisible(HomeCardId.DNS, false)
        val flow = MutableStateFlow(MainUiState())

        // Normal change returns the new layout.
        assertEquals(targetLayout, updateHomeCardLayoutState(flow) { targetLayout })
        assertEquals(targetLayout, flow.value.homeCardLayout)

        // No-op returns null so nothing redundant is persisted.
        assertNull(updateHomeCardLayoutState(flow) { targetLayout })

        // Simulate CAS contention: first attempt computes a new layout, then a concurrent writer
        // lands that same layout before compareAndSet, making the retry a no-op.
        val flowUnderContention = MutableStateFlow(MainUiState())
        var attempts = 0
        val resultAfterNoOpRetry = updateHomeCardLayoutState(flowUnderContention) { cur ->
            attempts++
            if (attempts == 1) {
                flowUnderContention.value = flowUnderContention.value.copy(
                    homeCardLayout = targetLayout,
                    settingsBusy = true,
                )
            }
            targetLayout
        }
        assertEquals(2, attempts)
        assertNull(resultAfterNoOpRetry)
    }

    @Test
    fun clearObservabilityHistoryReportsDisconnectedAndRemoteFailures() {
        val disconnected = clearObservabilityHistoryWith(null)
        assertFalse(disconnected.ok)
        assertEquals("核心服务未连接", disconnected.message)

        val failedWithDetail = clearObservabilityHistoryWith { throw IllegalStateException("Binder 已断开") }
        assertFalse(failedWithDetail.ok)
        assertEquals("清空历史记录失败：Binder 已断开", failedWithDetail.message)

        val failedWithoutDetail = clearObservabilityHistoryWith { throw IllegalStateException("") }
        assertFalse(failedWithoutDetail.ok)
        assertEquals("清空历史记录失败", failedWithoutDetail.message)

        var invoked = false
        val succeeded = clearObservabilityHistoryWith { invoked = true }
        assertTrue(invoked)
        assertTrue(succeeded.ok)
        assertEquals("历史记录已清空", succeeded.message)
    }

    @Test
    fun dockTabOrderPlacesProxiesBeforeConfigure() {
        assertEquals(
            listOf(AppTab.DASHBOARD, AppTab.PROXIES, AppTab.CONFIGURE, AppTab.MORE),
            DockTabs.map { it.first },
        )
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
