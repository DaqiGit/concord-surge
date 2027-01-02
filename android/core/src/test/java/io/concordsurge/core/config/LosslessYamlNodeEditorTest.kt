package io.concordsurge.core.config

import io.concordsurge.shared.model.ProxyGroupDraft
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LosslessYamlNodeEditorTest {

    private val sampleYaml = """
        # Top-level user comment
        mixed-port: 7890
        mode: rule
        dns:
          enable: true
          enhanced-mode: fake-ip
        proxies:
          - name: HK-Snell
            type: snell
            server: hk.example.com
            port: 10086
            psk: old-psk
            version: 5
            udp: true
            dialer-proxy: Relay-Group
            smux:
              enabled: true
              protocol: h2mux
            obfs-opts:
              mode: tls
              host: www.apple.com
            x-custom-snell: keep-me
          - name: JP-VLESS
            type: vless
            server: jp.example.com
            port: 443
            uuid: 11111111-1111-1111-1111-111111111111
            tls: true
            servername: www.microsoft.com
            flow: xtls-rprx-vision
            client-fingerprint: chrome
            reality-opts:
              public-key: pubkey-original
              short-id: abcd1234
            ws-opts:
              path: /ws
              headers:
                Host: cdn.example.com
            amnezia-wg-option:
              jc: 4
            dialer-proxy: Landing
        proxy-groups:
          - name: PROXY
            type: select
            proxies:
              - Auto
              - HK-Snell
              - JP-VLESS
              - DIRECT
          - name: Auto
            type: url-test
            proxies:
              - HK-Snell
              - JP-VLESS
        rules:
          - GEOIP,CN,DIRECT
          - MATCH,PROXY
    """.trimIndent() + "\n"

    @Test
    fun editSnellNodePreservesUnknownAndAdvancedFieldsAndComments() {
        val patch = buildJsonObject {
            put("port", 20443)
            put("psk", "new-strong-psk")
        }
        val (updatedYaml, updatedMap) = LosslessYamlNodeEditor.upsertNodeFromPatch(
            yaml = sampleYaml,
            originalName = "HK-Snell",
            patch = patch,
        )

        assertEquals(20443, updatedMap["port"])
        assertEquals("new-strong-psk", updatedMap["psk"])
        // Untouched & unknown fields must survive verbatim
        assertEquals("Relay-Group", updatedMap["dialer-proxy"])
        assertEquals("keep-me", updatedMap["x-custom-snell"])
        val smux = updatedMap["smux"] as? Map<*, *>
        assertNotNull(smux)
        assertEquals(true, smux!!["enabled"])
        assertEquals("h2mux", smux["protocol"])
        val obfs = updatedMap["obfs-opts"] as? Map<*, *>
        assertEquals("tls", obfs?.get("mode"))
        assertEquals("www.apple.com", obfs?.get("host"))

        // Untouched sections & comments remain intact
        assertTrue(updatedYaml.contains("# Top-level user comment"))
        assertTrue(updatedYaml.contains("enhanced-mode: fake-ip"))
        assertTrue(updatedYaml.contains("GEOIP,CN,DIRECT"))
    }

    @Test
    fun editVlessNodePreservesRealityOptsWsOptsAndUnknownExtensions() {
        val patch = buildJsonObject {
            put("port", 8443)
            put("uuid", "22222222-2222-2222-2222-222222222222")
        }
        val (updatedYaml, updatedMap) = LosslessYamlNodeEditor.upsertNodeFromPatch(
            yaml = sampleYaml,
            originalName = "JP-VLESS",
            patch = patch,
        )

        assertEquals(8443, updatedMap["port"])
        assertEquals("22222222-2222-2222-2222-222222222222", updatedMap["uuid"])
        val reality = updatedMap["reality-opts"] as? Map<*, *>
        assertEquals("pubkey-original", reality?.get("public-key"))
        assertEquals("abcd1234", reality?.get("short-id"))
        val ws = updatedMap["ws-opts"] as? Map<*, *>
        assertEquals("/ws", ws?.get("path"))
        assertEquals("Landing", updatedMap["dialer-proxy"])
        assertNotNull(updatedMap["amnezia-wg-option"])

        // Round-trip re-parse check
        val reloaded = LosslessYamlNodeEditor.extractProxyNodes(updatedYaml).first { it.name == "JP-VLESS" }
        assertEquals(8443, reloaded.port)
        assertEquals("Landing", reloaded.rawMap["dialer-proxy"])
    }

    @Test
    fun addRenameDuplicateAndDeleteSyncProxyGroupsCleanly() {
        // 1. Add new node and attach to PROXY group
        val addPatch = buildJsonObject {
            put("name", "SG-HY2")
            put("type", "hysteria2")
            put("server", "sg.example.com")
            put("port", 443)
            put("password", "secret")
        }
        val (afterAdd, _) = LosslessYamlNodeEditor.upsertNodeFromPatch(
            yaml = sampleYaml,
            originalName = null,
            patch = addPatch,
            targetGroups = listOf("PROXY"),
        )
        val addedNode = LosslessYamlNodeEditor.extractProxyNodes(afterAdd).first { it.name == "SG-HY2" }
        assertEquals(listOf("PROXY"), addedNode.memberGroups)

        // 2. Rename HK-Snell -> HK-Snell-v5 and verify both PROXY and Auto updated
        val (afterRename, _) = LosslessYamlNodeEditor.upsertNodeFromPatch(
            yaml = afterAdd,
            originalName = "HK-Snell",
            patch = buildJsonObject { put("name", "HK-Snell-v5") },
        )
        val renamedNode = LosslessYamlNodeEditor.extractProxyNodes(afterRename).first { it.name == "HK-Snell-v5" }
        assertEquals(listOf("PROXY", "Auto"), renamedNode.memberGroups)
        assertFalse(afterRename.contains("HK-Snell\n"))

        // 3. Duplicate SG-HY2
        val (afterDup, copyName) = LosslessYamlNodeEditor.duplicateNode(afterRename, "SG-HY2")
        assertEquals("SG-HY2 (Copy)", copyName)
        val dupNode = LosslessYamlNodeEditor.extractProxyNodes(afterDup).first { it.name == copyName }
        assertEquals(listOf("PROXY"), dupNode.memberGroups)

        // 4. Delete HK-Snell-v5 and verify no dangling references remain
        val afterDelete = LosslessYamlNodeEditor.deleteNode(afterDup, "HK-Snell-v5")
        val remainingNames = LosslessYamlNodeEditor.extractProxyNodes(afterDelete).map { it.name }
        assertFalse("HK-Snell-v5" in remainingNames)
        assertFalse(afterDelete.contains("HK-Snell-v5"))
    }

    @Test
    fun buildProfileFromConvertedProxiesWrapsIntoReadyToRunTemplate() {
        val converted = listOf(
            linkedMapOf<String, Any?>(
                "name" to "US-01",
                "type" to "vless",
                "server" to "us.example.com",
                "port" to 443,
                "uuid" to "aaa",
            ),
            linkedMapOf<String, Any?>(
                "name" to "US-01",
                "type" to "trojan",
                "server" to "us2.example.com",
                "port" to 443,
                "password" to "bbb",
            ),
        )
        val yaml = LosslessYamlNodeEditor.buildProfileFromConvertedProxies(converted)
        val nodes = LosslessYamlNodeEditor.extractProxyNodes(yaml)
        assertEquals(listOf("US-01", "US-01 #2"), nodes.map { it.name })
        assertTrue(nodes[0].memberGroups.containsAll(listOf("PROXY", "Auto")))
        assertTrue(nodes[1].memberGroups.containsAll(listOf("PROXY", "Auto")))
        val autoGroup = LosslessYamlNodeEditor.getProxyGroupEditData(yaml, "Auto")
        assertTrue(autoGroup.found)
        assertEquals("smart", autoGroup.type)
        assertEquals(listOf("US-01", "US-01 #2"), autoGroup.proxies)
        assertTrue(YamlRuleEditor.listRules(yaml).any { it.startsWith("MATCH,") })
    }

    @Test
    fun proxyGroupCreateRenameAndDeletePropagateCleanlyAndKeepComments() {
        // 1. Add a new url-test group
        val (afterAdd, addedMap) = LosslessYamlNodeEditor.upsertProxyGroup(
            yaml = sampleYaml,
            originalName = null,
            draft = ProxyGroupDraft(
                name = "JP-Auto",
                type = "url-test",
                proxies = listOf("JP-VLESS", "HK-Snell"),
                url = "https://www.gstatic.com/generate_204",
                interval = 180,
                tolerance = 50,
            ),
        )
        assertEquals("JP-Auto", addedMap["name"])
        assertEquals("url-test", addedMap["type"])
        assertEquals(180, addedMap["interval"])
        assertTrue(afterAdd.contains("# Top-level user comment"))
        assertTrue("JP-Auto" in LosslessYamlNodeEditor.extractGroupNames(afterAdd))

        // 2. Rename PROXY -> MainProxy and verify rule target updates
        val editData = LosslessYamlNodeEditor.getProxyGroupEditData(afterAdd, "PROXY")
        assertTrue(editData.found)
        assertEquals("select", editData.type)
        val (afterRename, _) = LosslessYamlNodeEditor.upsertProxyGroup(
            yaml = afterAdd,
            originalName = "PROXY",
            draft = ProxyGroupDraft(
                name = "MainProxy",
                type = "select",
                proxies = listOf("JP-Auto", "Auto", "DIRECT"),
            ),
        )
        assertTrue("MainProxy" in LosslessYamlNodeEditor.extractGroupNames(afterRename))
        assertFalse("PROXY" in LosslessYamlNodeEditor.extractGroupNames(afterRename))
        assertTrue(YamlRuleEditor.listRules(afterRename).any { it == "MATCH,MainProxy" })

        // 3. Delete Auto and verify references inside MainProxy are cleaned up
        val afterDelete = LosslessYamlNodeEditor.deleteProxyGroup(afterRename, "Auto")
        assertFalse("Auto" in LosslessYamlNodeEditor.extractGroupNames(afterDelete))
        val mainAfter = LosslessYamlNodeEditor.getProxyGroupEditData(afterDelete, "MainProxy")
        assertEquals(listOf("JP-Auto", "DIRECT"), mainAfter.proxies)
    }

    @Test
    fun smartGroupEditPreservesUnexposedFieldsAndCreatesNewSmartGroup() {
        val smartYaml = """
            proxy-groups:
              - name: Smart-Auto
                type: smart
                proxies:
                  - HK-Snell
                  - JP-VLESS
                url: https://cp.cloudflare.com/generate_204
                interval: 120
                tolerance: 30
                policy-priority: "HK:1.2;JP:0.8"
                uselightgbm: true
                collectdata: true
                prefer-asn: true
                icon: https://example.com/smart.png
                lazy: false
            proxies:
              - name: HK-Snell
                type: snell
                server: hk.example.com
                port: 443
              - name: JP-VLESS
                type: vless
                server: jp.example.com
                port: 443
        """.trimIndent() + "\n"

        val editData = LosslessYamlNodeEditor.getProxyGroupEditData(smartYaml, "Smart-Auto")
        assertTrue(editData.found)
        assertEquals("smart", editData.type)
        assertEquals("https://cp.cloudflare.com/generate_204", editData.url)
        assertEquals(120, editData.interval)

        val (savedYaml, savedMap) = LosslessYamlNodeEditor.upsertProxyGroup(
            yaml = smartYaml,
            originalName = "Smart-Auto",
            draft = ProxyGroupDraft(
                name = editData.name,
                type = editData.type,
                proxies = editData.proxies,
                use = editData.use,
                url = "https://www.gstatic.com/generate_204",
                interval = 180,
                tolerance = null,
                strategy = "",
                hidden = editData.hidden,
                includeAll = editData.includeAll,
                filter = editData.filter,
            ),
        )
        assertEquals("smart", savedMap["type"])
        assertEquals("https://www.gstatic.com/generate_204", savedMap["url"])
        assertEquals(180, savedMap["interval"])
        assertEquals(30, savedMap["tolerance"])
        assertEquals("HK:1.2;JP:0.8", savedMap["policy-priority"])
        assertEquals(true, savedMap["uselightgbm"])
        assertEquals(true, savedMap["collectdata"])
        assertEquals(true, savedMap["prefer-asn"])
        assertEquals("https://example.com/smart.png", savedMap["icon"])
        assertEquals(false, savedMap["lazy"])
        assertTrue(savedYaml.contains("type: smart"))

        // Create a brand new smart group
        val (_, createdMap) = LosslessYamlNodeEditor.upsertProxyGroup(
            yaml = savedYaml,
            originalName = null,
            draft = ProxyGroupDraft(
                name = "New-Smart",
                type = "smart",
                proxies = listOf("HK-Snell", "JP-VLESS"),
                url = "https://www.gstatic.com/generate_204",
                interval = 240,
            ),
        )
        assertEquals("New-Smart", createdMap["name"])
        assertEquals("smart", createdMap["type"])
        assertEquals("https://www.gstatic.com/generate_204", createdMap["url"])
        assertEquals(240, createdMap["interval"])
        assertEquals(listOf("HK-Snell", "JP-VLESS"), createdMap["proxies"])
        assertFalse(createdMap.containsKey("tolerance"))
        assertFalse(createdMap.containsKey("strategy"))
    }

    @Test
    fun unknownProxyGroupTypePreservesTypeAndAllUnexposedFields() {
        val customYaml = """
            proxy-groups:
              - name: Custom-Group
                type: my-custom-group
                proxies:
                  - HK-Snell
                url: https://cp.cloudflare.com/generate_204
                interval: 90
                tolerance: 25
                strategy: round-robin
                include-all-proxies: true
                include-all-providers: true
                extra-opt: keep-this-value
            proxies:
              - name: HK-Snell
                type: snell
                server: hk.example.com
                port: 443
        """.trimIndent() + "\n"

        val editData = LosslessYamlNodeEditor.getProxyGroupEditData(customYaml, "Custom-Group")
        assertTrue(editData.found)
        assertEquals("my-custom-group", editData.type)

        val (_, savedMap) = LosslessYamlNodeEditor.upsertProxyGroup(
            yaml = customYaml,
            originalName = "Custom-Group",
            draft = ProxyGroupDraft(
                name = editData.name,
                type = editData.type,
                proxies = editData.proxies,
                use = editData.use,
                url = "",
                interval = null,
                tolerance = null,
                strategy = "",
                hidden = editData.hidden,
                includeAll = editData.includeAll,
                filter = editData.filter,
            ),
        )
        assertEquals("my-custom-group", savedMap["type"])
        assertEquals("https://cp.cloudflare.com/generate_204", savedMap["url"])
        assertEquals(90, savedMap["interval"])
        assertEquals(25, savedMap["tolerance"])
        assertEquals("round-robin", savedMap["strategy"])
        assertEquals(true, savedMap["include-all-proxies"])
        assertEquals(true, savedMap["include-all-providers"])
        assertEquals("keep-this-value", savedMap["extra-opt"])
    }

    @Test
    fun snellReuseTfoShadowTlsAndVersionDowngradeRoundTripLosslessly() {
        val patchEnable = buildJsonObject {
            put("reuse", true)
            put("tfo", true)
            put(
                "obfs-opts",
                buildJsonObject {
                    put("mode", "shadow-tls")
                    put("host", "decoy.example.com")
                    put("password", "st-secret")
                    put("version", 3)
                },
            )
        }
        val (yamlWithReuse, mapWithReuse) = LosslessYamlNodeEditor.upsertNodeFromPatch(
            yaml = sampleYaml,
            originalName = "HK-Snell",
            patch = patchEnable,
        )
        assertEquals(true, mapWithReuse["reuse"])
        assertEquals(true, mapWithReuse["tfo"])
        val obfs = mapWithReuse["obfs-opts"] as? Map<*, *>
        assertEquals("shadow-tls", obfs?.get("mode"))
        assertEquals("st-secret", obfs?.get("password"))
        assertEquals(3, obfs?.get("version"))
        assertEquals("keep-me", mapWithReuse["x-custom-snell"])
        assertTrue(yamlWithReuse.contains("# Top-level user comment"))

        // Downgrading to Snell v3 with removedKeys = setOf("reuse") cleanly deletes reuse
        val (yamlDowngraded, mapDowngraded) = LosslessYamlNodeEditor.upsertNodeFromPatch(
            yaml = yamlWithReuse,
            originalName = "HK-Snell",
            patch = buildJsonObject { put("version", 3) },
            removedKeys = setOf("reuse"),
        )
        assertEquals(3, mapDowngraded["version"])
        assertFalse(mapDowngraded.containsKey("reuse"))
        assertEquals(true, mapDowngraded["tfo"])
        assertTrue(yamlDowngraded.contains("# Top-level user comment"))
    }

    @Test
    fun getNodeEditDataProvidesAvailableNodesExcludingSelfForDialerProxyPicker() {
        val editData = LosslessYamlNodeEditor.getNodeEditData(sampleYaml, "HK-Snell")
        assertTrue(editData.found)
        assertEquals(listOf("JP-VLESS"), editData.availableNodes)
        assertEquals(listOf("PROXY", "Auto"), editData.availableGroups)

        val newData = LosslessYamlNodeEditor.getNodeEditData(sampleYaml, "")
        assertFalse(newData.found)
        assertEquals(listOf("HK-Snell", "JP-VLESS"), newData.availableNodes)
        assertEquals(listOf("PROXY", "Auto"), newData.availableGroups)
    }

    @Test
    fun nodeProtocolsCarriesSnellReuseOnlyForSnellAndSupportsAnyTls() {
        assertTrue(NodeProtocols.carries("snell", "reuse"))
        assertFalse(NodeProtocols.carries("vless", "reuse"))
        assertFalse(NodeProtocols.carries("trojan", "reuse"))

        assertTrue(NodeProtocols.carries("anytls", "password"))
        assertTrue(NodeProtocols.carries("anytls", "sni"))
        assertTrue(NodeProtocols.carries("anytls", "disable-reuse"))
        assertTrue(NodeProtocols.carries("anytls", "min-idle-session"))
        assertTrue(NodeProtocols.carries("anytls", "idle-session-timeout"))
        assertEquals(mapOf("udp" to true), NodeProtocols.defaultsFor("anytls"))

        val node = linkedMapOf<String, Any?>(
            "name" to "n",
            "type" to "snell",
            "server" to "h",
            "port" to 443,
            "psk" to "p",
            "reuse" to true,
            "tfo" to true,
        )
        NodeProtocols.switchType(node, "vless")
        assertFalse(node.containsKey("reuse"))
        assertEquals(true, node["tfo"])
    }
}
