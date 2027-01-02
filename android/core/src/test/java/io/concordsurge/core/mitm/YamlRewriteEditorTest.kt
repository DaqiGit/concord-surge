package io.concordsurge.core.mitm

import io.concordsurge.core.config.YamlConfigEditor
import io.concordsurge.shared.model.MitmAdvancedUpdateRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YamlRewriteEditorTest {

    @Test
    fun roundTripsRewritesMapLocalH2AndModulePolicyWhilePreservingCommentsAndOtherSections() {
        val yaml = """
            # Top-level user comment
            mode: rule
            mitm:
              # Keep mitm comment
              enable: true
              decrypt-tls: true
              hostname:
                - "*.example.com"
              limits:
                capture-entries: 500
              script:
                - "checkin=type=cron,cronexp=0 9 * * *,script-path=https://example.com/a.js"
            proxies:
              - name: node-a
                type: snell
                server: 1.2.3.4
                port: 443
                x-custom: keep
            rules:
              - MATCH,DIRECT
        """.trimIndent() + "\n"

        val updated = YamlRewriteEditor.applyUpdate(
            yaml = yaml,
            update = MitmAdvancedUpdateRequest(
                h2 = true,
                urlRewrite = listOf(
                    "^https://example\\.com/ad - reject",
                    "^https://old\\.com/(.*) https://new.com/\$1 302",
                ),
                headerRewrite = listOf(
                    "http-request ^https://api\\.example\\.com header-add X-Debug \"1\"",
                ),
                bodyRewrite = listOf(
                    "http-response-jq ^https://api\\.example\\.com '.ads = []'",
                ),
                mapLocal = listOf(
                    "^https://api\\.example\\.com/mock data-type=text data=\"{\\\"ok\\\":true}\" status-code=200",
                ),
                modulePolicy = linkedMapOf(
                    "PROXY" to "节点选择",
                    "Apple" to "DIRECT",
                ),
            ),
        )

        // Untouched comments & sections survive
        assertTrue(updated.contains("# Top-level user comment"))
        assertTrue(updated.contains("# Keep mitm comment"))
        assertTrue(updated.contains("capture-entries: 500"))
        assertTrue(updated.contains("x-custom: keep"))
        assertTrue(updated.contains("checkin=type=cron"))

        // Read back losslessly
        val parsed = YamlRewriteEditor.readRewriteConfig(updated)
        assertTrue(parsed.h2)
        assertEquals(2, parsed.urlRewrite.size)
        assertEquals("^https://example\\.com/ad - reject", parsed.urlRewrite[0])
        assertEquals(listOf("http-request ^https://api\\.example\\.com header-add X-Debug \"1\""), parsed.headerRewrite)
        assertEquals(listOf("http-response-jq ^https://api\\.example\\.com '.ads = []'"), parsed.bodyRewrite)
        assertEquals(
            listOf("^https://api\\.example\\.com/mock data-type=text data=\"{\\\"ok\\\":true}\" status-code=200"),
            parsed.mapLocal,
        )
        assertEquals(mapOf("PROXY" to "节点选择", "Apple" to "DIRECT"), parsed.modulePolicy)

        // Existing MitmConfigState also sees h2=true
        val mitmState = YamlConfigEditor.readMitmConfigFromYaml(updated)
        assertTrue(mitmState.enable)
        assertTrue(mitmState.decryptTls)
        assertTrue(mitmState.h2)
        assertEquals(listOf("*.example.com"), mitmState.hostnames)

        // Profile scripts remain readable
        assertEquals(1, YamlRewriteEditor.readProfileScriptLines(updated).size)

        // Partial update of h2=false leaves rewrites & module-policy untouched
        val h2Off = YamlRewriteEditor.updateH2InYaml(updated, false)
        val afterH2Off = YamlRewriteEditor.readRewriteConfig(h2Off)
        assertFalse(afterH2Off.h2)
        assertEquals(parsed.urlRewrite, afterH2Off.urlRewrite)
        assertEquals(parsed.modulePolicy, afterH2Off.modulePolicy)

        // Clearing rewrites and module-policy removes those keys cleanly
        val cleared = YamlRewriteEditor.applyUpdate(
            yaml = h2Off,
            update = MitmAdvancedUpdateRequest(
                urlRewrite = emptyList(),
                headerRewrite = emptyList(),
                bodyRewrite = emptyList(),
                mapLocal = emptyList(),
                modulePolicy = emptyMap(),
            ),
        )
        val afterClear = YamlRewriteEditor.readRewriteConfig(cleared)
        assertTrue(afterClear.urlRewrite.isEmpty())
        assertTrue(afterClear.headerRewrite.isEmpty())
        assertTrue(afterClear.bodyRewrite.isEmpty())
        assertTrue(afterClear.mapLocal.isEmpty())
        assertTrue(afterClear.modulePolicy.isEmpty())
        assertFalse(cleared.contains("url-rewrite:"))
        assertFalse(cleared.contains("module-policy:"))
    }

    @Test
    fun createsMitmBlockWhenAbsentAndExpandsFlowMapping() {
        val noMitm = """
            mode: rule
            rules:
              - MATCH,DIRECT
        """.trimIndent() + "\n"

        val added = YamlRewriteEditor.updateRewritesInYaml(
            yaml = noMitm,
            urlRewrite = listOf("^https://ad\\.test - reject"),
            headerRewrite = emptyList(),
            bodyRewrite = emptyList(),
            mapLocal = emptyList(),
        )
        assertEquals(listOf("^https://ad\\.test - reject"), YamlRewriteEditor.readRewriteConfig(added).urlRewrite)

        val flowMitm = """
            mode: rule
            mitm: { enable: true, decrypt-tls: true }
            rules:
              - MATCH,DIRECT
        """.trimIndent() + "\n"

        val expanded = YamlRewriteEditor.updateH2InYaml(flowMitm, true)
        assertTrue(YamlRewriteEditor.readH2(expanded))
        assertTrue(YamlConfigEditor.readMitmConfigFromYaml(expanded).enable)
    }
}
