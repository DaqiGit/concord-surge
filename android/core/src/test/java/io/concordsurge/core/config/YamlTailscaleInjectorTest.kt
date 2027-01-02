package io.concordsurge.core.config

import io.concordsurge.shared.model.CONTROLLER_ANY_ADDRESS
import io.concordsurge.shared.model.CONTROLLER_LOOPBACK_ADDRESS
import io.concordsurge.shared.model.ControllerConfig
import io.concordsurge.shared.model.TailscaleConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YamlTailscaleInjectorTest {

    private val profile = """
        mode: rule
        proxies:
          - name: HK-01
            type: ss
            server: 1.2.3.4
            port: 443
            cipher: aes-256-gcm
            password: pw
        proxy-groups:
          - name: Proxy
            type: select
            proxies:
              - HK-01
        rules:
          - MATCH,Proxy
    """.trimIndent() + "\n"

    @Test
    fun injectsMeshTailscaleWhenEnabledAndPreservesOtherSections() {
        val cfg = TailscaleConfig(
            enable = true,
            hostname = "mi10-ultra",
            controlUrl = "https://hs.example.com",
            acceptRoutes = true,
            exitNode = "100.64.0.2",
            dialerProxy = "Proxy",
        )
        val out = YamlTailscaleInjector.applyOverlay(profile, cfg)
        val root = LosslessYamlNodeEditor.parseRootMapStrict(out)
        val mesh = root["mesh"] as Map<*, *>
        val ts = mesh["tailscale"] as Map<*, *>
        assertEquals(true, ts["enable"])
        assertEquals("tailscale", ts["state-dir"])
        assertEquals("mi10-ultra", ts["hostname"])
        assertEquals("https://hs.example.com", ts["control-url"])
        assertEquals(true, ts["accept-routes"])
        assertEquals("100.64.0.2", ts["exit-node"])
        assertEquals("Proxy", ts["dialer-proxy"])
    }

    @Test
    fun dropsMissingDialerProxySoProfileSwitchNeverBreaks() {
        val cfg = TailscaleConfig(enable = true, dialerProxy = "NonExistentGroup")
        val out = YamlTailscaleInjector.applyOverlay(profile, cfg)
        val root = LosslessYamlNodeEditor.parseRootMapStrict(out)
        val ts = (root["mesh"] as Map<*, *>)["tailscale"] as Map<*, *>
        assertFalse(ts.containsKey("dialer-proxy"))
    }

    @Test
    fun computesEffectiveInboundPortsIncludingControllerWhenLanEnabled() {
        val ts = TailscaleConfig(
            enable = true,
            exposeControllerPort = true,
            inboundTcpPorts = listOf(8080, 22),
            inboundUdpPorts = listOf(5353),
        )
        val lanCtrl = ControllerConfig(enabled = true, bindAddress = CONTROLLER_ANY_ADDRESS, port = 19091)
        val res = YamlTailscaleInjector.effectiveInboundPorts(ts, lanCtrl)
        assertTrue(res.controllerExposed)
        assertEquals(listOf(22, 8080, 19091), res.tcp)
        assertEquals(listOf(5353), res.udp)

        val localCtrl = ControllerConfig(enabled = true, bindAddress = CONTROLLER_LOOPBACK_ADDRESS, port = 19091)
        val localRes = YamlTailscaleInjector.effectiveInboundPorts(ts, localCtrl)
        assertFalse(localRes.controllerExposed)
        assertEquals(listOf(22, 8080), localRes.tcp)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsTcpPort1ReservedForPeerApi() {
        YamlTailscaleInjector.validate(TailscaleConfig(enable = true, inboundTcpPorts = listOf(1)))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsTailscaleAsOwnDialerProxy() {
        YamlTailscaleInjector.validate(TailscaleConfig(enable = true, dialerProxy = "TAILSCALE"))
    }

    @Test
    fun zeroParseFastPathInjectsMeshWithoutParsingWhenNoCustomDialerOrExistingMesh() {
        val cfg = TailscaleConfig(
            enable = true,
            hostname = "pixel-test",
            acceptRoutes = true,
            dialerProxy = "DIRECT",
        )
        val before = SafeYaml.parseCount.get()
        val out = YamlTailscaleInjector.applyOverlay(profile, cfg)
        val parses = SafeYaml.parseCount.get() - before
        assertEquals("Expected 0 SnakeYAML parses when mesh is absent and dialer is DIRECT", 0L, parses)

        val root = LosslessYamlNodeEditor.parseRootMapStrict(out)
        val ts = (root["mesh"] as Map<*, *>)["tailscale"] as Map<*, *>
        assertEquals(true, ts["enable"])
        assertEquals("pixel-test", ts["hostname"])
        assertEquals(true, ts["accept-routes"])
        assertFalse(ts.containsKey("dialer-proxy"))

        // Re-applying onto YAML that already has `mesh:` must fall back cleanly and replace idempotently.
        val out2 = YamlTailscaleInjector.applyOverlay(out, cfg.copy(hostname = "pixel-test-2"))
        val ts2 = (LosslessYamlNodeEditor.parseRootMapStrict(out2)["mesh"] as Map<*, *>)["tailscale"] as Map<*, *>
        assertEquals("pixel-test-2", ts2["hostname"])

        // Quoted `"mesh":` header must be replaced without emitting duplicate keys.
        val quotedMesh = "mode: rule\n\"mesh\":\n  other: 1\n"
        val out3 = YamlTailscaleInjector.applyOverlay(quotedMesh, cfg)
        val mesh3 = LosslessYamlNodeEditor.parseRootMapStrict(out3)["mesh"] as Map<*, *>
        assertEquals(1, (mesh3["other"] as Number).toInt())
        assertEquals("pixel-test", (mesh3["tailscale"] as Map<*, *>)["hostname"])
    }
}
