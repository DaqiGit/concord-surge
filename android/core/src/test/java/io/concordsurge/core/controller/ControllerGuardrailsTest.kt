package io.concordsurge.core.controller

import io.concordsurge.core.config.SafeYaml
import io.concordsurge.shared.model.ControllerAccessMode
import io.concordsurge.shared.model.ControllerAccessMode.FULL_CONTROL
import io.concordsurge.shared.model.ControllerAccessMode.READ_ONLY
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

class ControllerGuardrailsTest {

    // ---- 1. Access Mode Classification, Migration, and HTTP/MCP Gating ----

    @Test
    fun allToolsHaveExplicitAccessClassificationAndPostDiagnosticsAreReadOnly() {
        val byName = controllerTools.associateBy { it.name }
        val expectedReadOnly = setOf(
            "get_status",
            "list_proxy_groups",
            "test_delay",
            "match_rule",
            "list_temporary_rules",
            "dns_lookup",
            "geoip_lookup",
            "http_probe",
            "get_policy_stats",
            "list_connections",
            "export_connections",
            "get_logs",
            "list_mitm_exchanges",
            "get_mitm_exchange",
            "list_profiles",
            "list_profile_sections",
            "get_profile_section",
            "validate_config",
            "get_per_app_proxy",
            "list_rules",
            "list_modules",
            "get_tailscale_status",
            "tailscale_ping",
        )
        val expectedFullControl = setOf(
            "control_vpn",
            "set_outbound_mode",
            "select_proxy",
            "edit_temporary_rules",
            "flush_dns_cache",
            "kill_connection",
            "switch_profile",
            "update_profile",
            "add_profile",
            "reload_profile",
            "replace_profile_section",
            "edit_per_app_proxy",
            "edit_rules",
            "edit_module",
            "edit_tailscale",
            "tailscale_auth",
        )

        assertEquals(
            "Every tool in controllerTools must be explicitly accounted for",
            expectedReadOnly + expectedFullControl,
            byName.keys,
        )
        for (name in expectedReadOnly) {
            assertEquals("$name must be READ_ONLY", READ_ONLY, byName[name]?.access)
        }
        for (name in expectedFullControl) {
            assertEquals("$name must be FULL_CONTROL", FULL_CONTROL, byName[name]?.access)
        }
        // Verify POST diagnostic tools are NOT inferred as write tools from HTTP method.
        assertEquals("POST", byName["match_rule"]?.method)
        assertEquals(READ_ONLY, byName["match_rule"]?.access)
        assertEquals("POST", byName["http_probe"]?.method)
        assertEquals(READ_ONLY, byName["http_probe"]?.access)
        assertEquals("POST", byName["validate_config"]?.method)
        assertEquals(READ_ONLY, byName["validate_config"]?.access)
    }

    @Test
    fun accessModeMigrationPreservesExistingEnabledUsersAndDefaultsNewUsersToReadOnly() {
        // Explicit stored value always wins.
        assertEquals(READ_ONLY, resolveControllerAccessMode("read_only", enabled = true))
        assertEquals(FULL_CONTROL, resolveControllerAccessMode("full_control", enabled = false))
        assertEquals(READ_ONLY, resolveControllerAccessMode("READ_ONLY", enabled = true))

        // No stored value: already-enabled upgrades keep FULL_CONTROL; new/disabled users get READ_ONLY.
        assertEquals(FULL_CONTROL, resolveControllerAccessMode(null, enabled = true))
        assertEquals(READ_ONLY, resolveControllerAccessMode(null, enabled = false))

        // Patching `enabled = true` for a brand-new user freezes READ_ONLY so they don't silently become FULL_CONTROL.
        assertEquals(READ_ONLY, resolveAccessModeAfterPatch(priorStoredRaw = null, priorEnabled = false, patchedMode = null))
        // Patching port for an existing enabled user freezes FULL_CONTROL.
        assertEquals(FULL_CONTROL, resolveAccessModeAfterPatch(priorStoredRaw = null, priorEnabled = true, patchedMode = null))
        // Explicit mode change always applies.
        assertEquals(FULL_CONTROL, resolveAccessModeAfterPatch(priorStoredRaw = "read_only", priorEnabled = true, patchedMode = FULL_CONTROL))
        // Unrelated patch after migration does not overwrite stored value.
        assertNull(resolveAccessModeAfterPatch(priorStoredRaw = "read_only", priorEnabled = true, patchedMode = null))
    }

    @Test
    fun readOnlyModeBlocksFullControlAcrossRestAndMcpAndFullControlAllowsThem() {
        val token = "0123456789abcdef0123456789abcdef"
        var currentMode = READ_ONLY
        val executed = mutableListOf<String>()
        val server = ControllerHttpServer(
            bindAddress = "127.0.0.1",
            port = 0,
            token = { token },
            log = {},
            accessMode = { currentMode },
            run = { tool, _ ->
                executed += tool.name
                jsonOf("tool" to tool.name)
            },
        )
        server.start()
        try {
            fun send(method: String, path: String, body: String? = null): Pair<Int, JsonObject> {
                val conn = URL("http://127.0.0.1:${server.listeningPort}$path").openConnection() as HttpURLConnection
                conn.requestMethod = method
                conn.connectTimeout = 5_000
                conn.readTimeout = 5_000
                conn.setRequestProperty("Authorization", "Bearer $token")
                if (body != null) {
                    val bytes = body.toByteArray(Charsets.UTF_8)
                    conn.doOutput = true
                    conn.setFixedLengthStreamingMode(bytes.size)
                    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    conn.outputStream.use { it.write(bytes) }
                }
                val code = conn.responseCode
                val text = (if (code < 400) conn.inputStream else conn.errorStream)
                    ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                return code to controllerJson.parseToJsonElement(text).jsonObject
            }

            // READ_ONLY allows GET and POST read-only tools.
            assertEquals(200, send("GET", "/api/v1/status").first)
            assertEquals(200, send("POST", "/api/v1/diagnostics/match-rule", """{"target":"example.com"}""").first)
            assertEquals(200, send("POST", "/api/v1/profiles/validate", """{"content":"mode: rule\n"}""").first)

            // READ_ONLY rejects FULL_CONTROL REST tools with HTTP 403 forbidden without calling handler.
            val (modeStatus, modeJson) = send("POST", "/api/v1/mode", """{"mode":"global"}""")
            assertEquals(403, modeStatus)
            assertEquals("forbidden", modeJson.objectAt("error")?.text("code"))
            assertEquals(403, send("POST", "/api/v1/rules", """{"action":"add","rule":"DOMAIN,a.com,DIRECT"}""").first)
            assertEquals(403, send("POST", "/api/v1/vpn", """{"action":"stop"}""").first)
            assertFalse("set_outbound_mode" in executed)
            assertFalse("edit_rules" in executed)
            assertFalse("control_vpn" in executed)

            // READ_ONLY rejects FULL_CONTROL over MCP with isError=true + code=forbidden, while allowing READ_ONLY.
            val (_, mcpRead) = send(
                "POST",
                "/mcp",
                """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"match_rule","arguments":{"target":"example.com"}}}""",
            )
            assertFalse(mcpRead.objectAt("result")?.flag("isError") == true)

            val (mcpWriteHttp, mcpWrite) = send(
                "POST",
                "/mcp",
                """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"edit_rules","arguments":{"action":"add","rule":"DOMAIN,a.com,DIRECT"}}}""",
            )
            assertEquals(200, mcpWriteHttp)
            val mcpRes = mcpWrite.objectAt("result")!!
            assertTrue(mcpRes.flag("isError") == true)
            val errText = (mcpRes.arrayAt("content")?.firstOrNull() as? JsonObject)?.text("text").orEmpty()
            assertTrue("MCP error should carry forbidden code: $errText", "\"forbidden\"" in errText)
            assertFalse("edit_rules" in executed)

            // Switching live to FULL_CONTROL immediately permits REST and MCP write calls.
            currentMode = FULL_CONTROL
            assertEquals(200, send("POST", "/api/v1/mode", """{"mode":"global"}""").first)
            val (_, mcpWriteAllowed) = send(
                "POST",
                "/mcp",
                """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"edit_rules","arguments":{"action":"add","rule":"DOMAIN,a.com,DIRECT"}}}""",
            )
            assertFalse(mcpWriteAllowed.objectAt("result")?.flag("isError") == true)
            assertTrue("set_outbound_mode" in executed)
            assertTrue("edit_rules" in executed)
        } finally {
            server.stop()
        }
    }

    // ---- 2. Redaction & Reversible Placeholder Write-Back Guard ----

    @Test
    fun redactsAllSensitiveYamlFieldsPreservingCommentsNonSecretsAndEmojiOffsets() {
        val redactor = ControllerRedactor(hmacKey = ByteArray(32) { it.toByte() })
        val original = """
            mode: rule
            secret: top-controller-secret
            proxies:
              # Primary HK VLESS node with emoji
              - name: 🇭🇰 香港-01
                type: vless
                server: hk.example.com
                port: 443
                uuid: 11111111-2222-3333-4444-555555555555
                reality-opts:
                  public-key: real_pub_key_abc
                  short-id: 0123abcd
                ws-opts:
                  path: /ws
                  headers:
                    Host: cdn.example.com
                    Authorization: Bearer super-secret-ws-token
                    Cookie: session=topsecretcookie
              - { name: 🇯🇵 日本-SS, type: ss, server: jp.example.com, port: 8388, password: "ss:pass#with:chars", username: proxy-user-01 }
              - name: WG-01
                type: wireguard
                server: wg.example.com
                port: 51820
                private-key: wg-priv-key-secret
                pre-shared-key: unused
                psk: wg-psk-secret
              - name: HY2-01
                type: hysteria2
                server: hy2.example.com
                port: 443
                obfs-password: hy2-obfs-secret
                auth-str: hy2-auth-secret
            proxy-groups:
              - name: Auto
                type: url-test
                url: https://www.gstatic.com/generate_204
                proxies:
                  - 🇭🇰 香港-01
            proxy-providers:
              airport:
                type: http
                url: https://sub.airport.example/link/abc?token=subsecret999
                path: ./providers/airport.yaml
            mitm:
              enable: true
              ca-passphrase: ca-pass-secret
              ca-key: |
                -----BEGIN PRIVATE KEY-----
                MIIEvQIBADANBgkqhkiG9w0BAQEFAASCBKcwggSj
                -----END PRIVATE KEY-----
            rules:
              - DOMAIN-SUFFIX,example.com,DIRECT
        """.trimIndent() + "\n"

        val redacted = redactor.redactYaml(original)

        // All secrets are absent from redacted output.
        val forbiddenSecrets = listOf(
            "top-controller-secret",
            "11111111-2222-3333-4444-555555555555",
            "real_pub_key_abc",
            "0123abcd",
            "super-secret-ws-token",
            "session=topsecretcookie",
            "ss:pass#with:chars",
            "proxy-user-01",
            "wg-priv-key-secret",
            "wg-psk-secret",
            "hy2-obfs-secret",
            "hy2-auth-secret",
            "subsecret999",
            "https://sub.airport.example/link/abc",
            "ca-pass-secret",
            "BEGIN PRIVATE KEY",
            "MIIEvQIBADANBgkqhkiG9w0BAQEFAASCBKcwggSj",
        )
        for (secret in forbiddenSecrets) {
            assertFalse("Secret '$secret' must be redacted", secret in redacted)
        }

        // Non-sensitive fields, emoji names, comments, and benign health-check URLs stay intact.
        assertTrue("# Primary HK VLESS node with emoji" in redacted)
        assertTrue("name: 🇭🇰 香港-01" in redacted)
        assertTrue("server: hk.example.com" in redacted)
        assertTrue("port: 443" in redacted)
        assertTrue("Host: cdn.example.com" in redacted)
        assertTrue("url: https://www.gstatic.com/generate_204" in redacted)
        assertTrue("DOMAIN-SUFFIX,example.com,DIRECT" in redacted)

        // Redacted YAML remains valid YAML with deterministic placeholders.
        assertNotEquals(null, SafeYaml.load(redacted))
        assertTrue(redactor.placeholderFor("11111111-2222-3333-4444-555555555555") in redacted)
        assertTrue(redactor.placeholderFor("ss:pass#with:chars") in redacted)
    }

    @Test
    fun redactionFailsClosedOnUnparseableYamlWithoutLeakingRawText() {
        val redactor = ControllerRedactor(hmacKey = ByteArray(32) { 7 })
        val brokenYaml = "proxies:\n  - { name: broken, password: ultra-secret-do-not-leak\n"
        try {
            redactor.redactYaml(brokenYaml)
            fail("Expected redaction_failed exception")
        } catch (e: ControllerException) {
            assertEquals(500, e.status)
            assertEquals("redaction_failed", e.code)
            assertFalse("ultra-secret-do-not-leak" in e.message.orEmpty())
        }
    }

    @Test
    fun roundTripReadEditAndWriteBackRestoresSecretsAndCommentsLosslessly() {
        val redactor = ControllerRedactor(hmacKey = ByteArray(32) { 42 })
        val originalProfile = """
            mode: rule
            proxies:
              # Keep this node comment
              - name: 🇭🇰 HK-01
                type: vless
                server: hk.example.com
                port: 443
                uuid: 11111111-2222-3333-4444-555555555555
                reality-opts:
                  public-key: pub_key_xyz
                  short-id: "01234567"
              - { name: SS-01, type: ss, server: 1.2.3.4, port: 8388, password: "p@ss:word#1" }
            mitm:
              enable: true
              ca-key: |
                -----BEGIN PRIVATE KEY-----
                LINE1_SECRET_KEY
                LINE2_SECRET_KEY
                -----END PRIVATE KEY-----
            proxy-providers:
              sub1:
                type: http
                url: https://sub.example.com/clash?token=xyz&flag=1
        """.trimIndent() + "\n"

        // 1. Read redacted `ALL`, edit non-sensitive port & wrap one placeholder in quotes to test both styles.
        val redacted = redactor.redactYaml(originalProfile)
        val edited = redacted
            .replace("port: 443", "port: 8443")
            .replace(
                "uuid: ${redactor.placeholderFor("11111111-2222-3333-4444-555555555555")}",
                "uuid: \"${redactor.placeholderFor("11111111-2222-3333-4444-555555555555")}\"",
            )

        // 2. Restore on write-back and verify parsed values match originals bit-for-bit.
        val restored = redactor.restoreYamlForWrite(originalProfile, edited, "ALL")
        assertTrue("# Keep this node comment" in restored)
        assertTrue("port: 8443" in restored)
        assertFalse(ControllerRedactor.PLACEHOLDER_ANY_REGEX.containsMatchIn(restored))

        @Suppress("UNCHECKED_CAST")
        val root = SafeYaml.load(restored) as Map<String, Any?>
        val proxies = root["proxies"] as List<Map<String, Any?>>
        assertEquals(8443, proxies[0]["port"])
        assertEquals("11111111-2222-3333-4444-555555555555", proxies[0]["uuid"])
        val reality = proxies[0]["reality-opts"] as Map<String, Any?>
        assertEquals("pub_key_xyz", reality["public-key"])
        assertEquals("01234567", reality["short-id"])
        assertEquals("p@ss:word#1", proxies[1]["password"])

        val mitm = root["mitm"] as Map<String, Any?>
        val restoredKey = mitm["ca-key"] as String
        assertTrue(restoredKey.contains("-----BEGIN PRIVATE KEY-----"))
        assertTrue(restoredKey.contains("LINE1_SECRET_KEY"))
        assertTrue(restoredKey.contains("LINE2_SECRET_KEY"))
        assertTrue(restoredKey.contains("-----END PRIVATE KEY-----"))

        val providers = root["proxy-providers"] as Map<String, Map<String, Any?>>
        assertEquals("https://sub.example.com/clash?token=xyz&flag=1", providers["sub1"]?.get("url"))
    }

    @Test
    fun writeBackRejectsUnknownPlaceholdersAndBareRedactionSentinels() {
        val redactor = ControllerRedactor(hmacKey = ByteArray(32) { 9 })
        val original = """
            proxies:
              - name: SS-01
                type: ss
                server: 1.2.3.4
                port: 8388
                password: real-password-999
        """.trimIndent() + "\n"

        // 1. Unknown/forged placeholder rejected with 400.
        val forged = """
            proxies:
              - name: SS-01
                type: ss
                server: 1.2.3.4
                port: 8388
                password: __CONCORD_REDACTED_deadbeefcafe__
        """.trimIndent() + "\n"
        try {
            redactor.restoreYamlForWrite(original, forged, "proxies")
            fail("Expected 400 for unknown placeholder")
        } catch (e: ControllerException) {
            assertEquals(400, e.status)
            assertEquals("invalid_argument", e.code)
        }

        // 2. Bare `***` or `<redacted>` over existing secret rejected with 400.
        for (sentinel in listOf("\"***\"", "\"<redacted>\"", "\"[REDACTED]\"")) {
            val clobbered = """
                proxies:
                  - name: SS-01
                    type: ss
                    server: 1.2.3.4
                    port: 8388
                    password: $sentinel
            """.trimIndent() + "\n"
            try {
                redactor.restoreYamlForWrite(original, clobbered, "proxies")
                fail("Expected 400 for bare sentinel $sentinel")
            } catch (e: ControllerException) {
                assertEquals(400, e.status)
                assertEquals("invalid_argument", e.code)
            }
        }

        // 3. Deliberately setting a brand-new real password succeeds.
        val newRealPass = """
            proxies:
              - name: SS-01
                type: ss
                server: 1.2.3.4
                port: 8388
                password: brand-new-real-password
        """.trimIndent() + "\n"
        val restored = redactor.restoreYamlForWrite(original, newRealPass, "proxies")
        assertTrue("brand-new-real-password" in restored)
    }

    @Test
    fun redactsMitmExchangeHeadersAndSubscriptionUrls() {
        val redactor = ControllerRedactor(hmacKey = ByteArray(32) { 3 })

        assertEquals(
            "https://sub.example.com/<redacted>",
            redactor.redactUrl("https://user:pass@sub.example.com/api/sub?token=secret123"),
        )
        assertEquals("https://sub.example.com", redactor.redactUrl("https://sub.example.com"))
        assertEquals("", redactor.redactUrl(""))
        assertEquals("<redacted>", redactor.redactUrl("not-a-valid-url"))

        val exchange = jsonOf(
            "id" to 42,
            "url" to "https://api.example.com/v1/data?token=secretTok&page=2&api_key=k999",
            "originalUrl" to "https://user:pw@api.example.com/v1/data?access_token=abc",
            "requestHeaders" to mapOf(
                "Host" to listOf("api.example.com"),
                "Authorization" to listOf("Bearer jwt-secret-123"),
                "cookie" to listOf("sid=cookie-secret"),
                "X-Api-Key" to listOf("key-secret-456"),
                "X-Auth-Token" to "tok-secret-789",
                "User-Agent" to listOf("ConcordTest/1.0"),
            ),
            "responseHeaders" to mapOf(
                "Content-Type" to listOf("application/json"),
                "Set-Cookie" to listOf("session=resp-secret; HttpOnly"),
                "Proxy-Authorization" to listOf("Basic dXNlcjpwYXNz"),
            ),
        )

        val redacted = redactor.redactMitmExchange(exchange)
        val rawStr = redacted.toString()
        for (secret in listOf("secretTok", "k999", "user:pw", "jwt-secret-123", "cookie-secret", "key-secret-456", "tok-secret-789", "resp-secret", "dXNlcjpwYXNz")) {
            assertFalse("MITM secret '$secret' must be redacted", secret in rawStr)
        }
        assertTrue("page=2" in redacted.text("url").orEmpty())
        assertTrue("api.example.com" in redacted.text("url").orEmpty())

        val reqHeaders = redacted.objectAt("requestHeaders")!!
        assertEquals(listOf("api.example.com"), (reqHeaders["Host"] as JsonArray).texts())
        assertEquals(listOf("<redacted>"), (reqHeaders["Authorization"] as JsonArray).texts())
        assertEquals(listOf("<redacted>"), (reqHeaders["cookie"] as JsonArray).texts())
        assertEquals(listOf("<redacted>"), (reqHeaders["X-Api-Key"] as JsonArray).texts())
        assertEquals("<redacted>", reqHeaders.text("X-Auth-Token"))

        val respHeaders = redacted.objectAt("responseHeaders")!!
        assertEquals(listOf("application/json"), (respHeaders["Content-Type"] as JsonArray).texts())
        assertEquals(listOf("<redacted>"), (respHeaders["Set-Cookie"] as JsonArray).texts())
        assertEquals(listOf("<redacted>"), (respHeaders["Proxy-Authorization"] as JsonArray).texts())
    }

    // ---- 3. Coalesced Persistent Change Notification Logic ----

    @Test
    fun changeCoalescerFoldsRapidEditsWithin30sResetsAfterWindowAndNeverLeaksUrls() {
        val coalescer = ControllerChangeCoalescer(windowMs = 30_000L)

        val first = coalescer.record("p_1", "surge.yaml", "编辑规则", nowMs = 10_000L)
        assertEquals(1, first.coalescedCount)
        assertEquals("p_1", first.profileId)
        assertTrue("surge.yaml" in first.text)
        assertTrue("编辑规则" in first.text)

        val second = coalescer.record("p_1", "surge.yaml", "修改配置段", nowMs = 25_000L)
        assertEquals(2, second.coalescedCount)
        assertTrue("2 次" in second.text)
        assertTrue("修改配置段" in second.text)

        val third = coalescer.record("p_2", "backup.yaml", "切换配置", nowMs = 50_000L)
        assertEquals(3, third.coalescedCount)
        assertEquals("p_2", third.profileId)
        assertTrue("3 次" in third.text)
        assertTrue("切换配置" in third.text)

        // > 30s after last event (50_000 + 31_000 = 81_000) resets counter to 1.
        val afterTimeout = coalescer.record("p_2", "backup.yaml", "更新订阅", nowMs = 81_000L)
        assertEquals(1, afterTimeout.coalescedCount)
        assertTrue("更新订阅" in afterTimeout.text)

        // URL-like profile name must never leak into notification content.
        val urlSanitized = coalescer.record(
            profileId = "p_3",
            profileName = "https://sub.example.com/clash?token=supersecret",
            actionLabel = "更新订阅",
            nowMs = 120_000L,
        )
        assertFalse("supersecret" in urlSanitized.text)
        assertFalse("https://" in urlSanitized.text)
        assertTrue("当前配置" in urlSanitized.text)
    }
}
