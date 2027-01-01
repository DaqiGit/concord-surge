package io.concordsurge.core.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ControllerLogicTest {

    @Test
    fun temporaryRulesAddRemoveSetPolicy() {
        var list = emptyList<String>()
        list = TemporaryRules.add(list, listOf("DOMAIN-SUFFIX,example.com,Proxy"), null)
        assertEquals(listOf("DOMAIN-SUFFIX,example.com,Proxy"), list)

        list = TemporaryRules.add(list, listOf("DOMAIN,a.com"), "DIRECT")
        assertEquals(listOf("DOMAIN,a.com,DIRECT", "DOMAIN-SUFFIX,example.com,Proxy"), list)

        list = TemporaryRules.setPolicy(list, "DOMAIN-SUFFIX,example.com", "REJECT")
        assertEquals(listOf("DOMAIN,a.com,DIRECT", "DOMAIN-SUFFIX,example.com,REJECT"), list)

        list = TemporaryRules.remove(list, listOf("DOMAIN,a.com"))
        assertEquals(listOf("DOMAIN-SUFFIX,example.com,REJECT"), list)
    }

    @Test
    fun profileSectionsListReadPaginateAndReplace() {
        val yaml = """
            port: 7890
            mode: rule
            proxies:
              - name: node-a
                type: snell
            rules:
              - DOMAIN-SUFFIX,google.com,Proxy
              - MATCH,DIRECT
        """.trimIndent() + "\n"

        val (rev, sections) = ProfileSections.listSections(yaml)
        assertEquals(listOf("port", "mode", "proxies", "rules"), sections.map { it.name })
        assertEquals("list", sections.first { it.name == "rules" }.kind)
        assertEquals(2, sections.first { it.name == "rules" }.itemCount)

        val page1 = ProfileSections.getSection(yaml, "rules", offsetLine = 0, limitLines = 2)
        assertTrue(page1.exists)
        assertTrue(page1.truncated)
        assertEquals(3, page1.totalLines)
        assertEquals(rev, page1.revision)

        val replaced = ProfileSections.replaceSection(
            yaml,
            "rules",
            "rules:\n  - DOMAIN-SUFFIX,example.com,DIRECT\n  - MATCH,Proxy\n",
            rev,
        )
        assertTrue(replaced.contains("DOMAIN-SUFFIX,example.com,DIRECT"))
        assertFalse(replaced.contains("google.com"))

        try {
            ProfileSections.replaceSection(replaced, "rules", "rules:\n  - MATCH,DIRECT\n", rev)
            fail("expected revision_mismatch")
        } catch (e: ControllerException) {
            assertEquals(409, e.status)
            assertEquals("revision_mismatch", e.code)
        }
    }

    @Test
    fun authorizationAndHelpers() {
        val tok = generateControllerToken()
        assertEquals(32, tok.length)
        assertTrue(isAuthorized("Bearer $tok", null, tok))
        assertTrue(isAuthorized("bearer $tok", null, tok))
        assertTrue(isAuthorized(null, tok, tok))
        assertFalse(isAuthorized("Bearer wrong", null, tok))
        assertFalse(isAuthorized(null, null, tok))
        assertFalse(isAuthorized("Bearer ", null, ""))

        assertEquals("includeNodes", snakeToCamel("include_nodes"))
        assertEquals("flushFakeIp", snakeToCamel("flush_fake_ip"))

        assertTrue(isTailscaleIp(java.net.InetAddress.getByName("100.64.0.1")))
        assertTrue(isTailscaleIp(java.net.InetAddress.getByName("100.127.255.254")))
        assertFalse(isTailscaleIp(java.net.InetAddress.getByName("100.128.0.1")))
        assertFalse(isTailscaleIp(java.net.InetAddress.getByName("192.168.1.5")))
        assertTrue(isTailscaleIp(java.net.InetAddress.getByName("fd7a:115c:a1e0::1")))
        assertFalse(isTailscaleIp(java.net.InetAddress.getByName("fe80::1")))

        assertEquals("wifi", classifyNetworkInterface("wlan0"))
        assertEquals("wifi", classifyNetworkInterface("swlan0"))
        assertEquals("ethernet", classifyNetworkInterface("eth0"))
        assertEquals("ethernet", classifyNetworkInterface("rndis0"))
        assertEquals("cellular", classifyNetworkInterface("rmnet_data0"))
        assertEquals("cellular", classifyNetworkInterface("ccmni1"))
        assertEquals("other", classifyNetworkInterface("ap0"))
        assertEquals("other", classifyNetworkInterface("bridge0"))
        assertEquals("other", classifyNetworkInterface(""))
    }

    @Test
    fun connectionRecordToJsonEmitsCollapsedFieldsOnlyWhenFolded() {
        val plain = io.concordsurge.shared.model.RequestRecord(
            id = 1L,
            startMs = 1_700_000_000_000L,
            network = "tcp",
            destinationPort = 443,
            host = "ads.example",
            chains = listOf("REJECT-DROP"),
            active = false,
            collapsedCount = 1,
        )
        val plainJson = connectionRecordToJson(plain)
        assertFalse(plainJson.containsKey("collapsedCount"))
        assertFalse(plainJson.containsKey("collapsedSince"))

        val folded = plain.copy(
            id = 5L,
            collapsedCount = 4,
            collapsedSinceMs = 1_699_999_800_000L,
        )
        val foldedJson = connectionRecordToJson(folded)
        assertEquals("4", foldedJson["collapsedCount"].toString())
        assertTrue(foldedJson["collapsedSince"] != null)

        val foldedNoSince = folded.copy(collapsedSinceMs = 0L)
        val foldedNoSinceJson = connectionRecordToJson(foldedNoSince)
        assertEquals("4", foldedNoSinceJson["collapsedCount"].toString())
        assertFalse(foldedNoSinceJson.containsKey("collapsedSince"))

        val listConnectionsTool = controllerTools.first { it.name == "list_connections" }
        assertTrue(listConnectionsTool.describe()["description"].toString().contains("collapsedCount"))
    }

    @Test
    fun controllerModuleActionMapsSecurityExceptionAndFailureResultToStructured400AndMcpError() {
        val securityErr = try {
            kotlinx.coroutines.runBlocking {
                executeControllerModuleAction {
                    throw SecurityException("非法模块路径（越出 modules 目录）: modules/../ca.key")
                }
            }
            fail("Expected ControllerException for SecurityException")
            throw AssertionError("unreachable")
        } catch (e: ControllerException) {
            e
        }
        assertEquals(400, securityErr.status)
        assertEquals("invalid_argument", securityErr.code)
        assertTrue(securityErr.message.orEmpty().contains("非法模块路径"))

        val opFailErr = try {
            kotlinx.coroutines.runBlocking {
                executeControllerModuleAction {
                    io.concordsurge.shared.model.OperationResult(ok = false, message = "非法模块路径（越出 modules 目录）")
                }
            }
            fail("Expected ControllerException for ok=false OperationResult")
            throw AssertionError("unreachable")
        } catch (e: ControllerException) {
            e
        }
        assertEquals(400, opFailErr.status)
        assertEquals("module_operation_failed", opFailErr.code)
        assertTrue(opFailErr.message.orEmpty().contains("非法模块路径"))

        // Verify MCP tool call surfaces the mapped ControllerException as structured isError=true rather than crashing.
        val mcp = ControllerMcp(
            tools = listOf(controllerTools.first { it.name == "edit_module" }),
        ) { _, _ ->
            executeControllerModuleAction {
                throw SecurityException("非法模块路径（越出 modules 目录）: modules/../ca.key")
            }
            jsonOf()
        }
        val response = kotlinx.coroutines.runBlocking {
            mcp.answer(
                jsonOf(
                    "jsonrpc" to "2.0",
                    "id" to 7,
                    "method" to "tools/call",
                    "params" to mapOf(
                        "name" to "edit_module",
                        "arguments" to mapOf("action" to "update", "name" to "Evil"),
                    ),
                ),
            )
        } as kotlinx.serialization.json.JsonObject
        val resultObj = response.objectAt("result")!!
        assertEquals(true, resultObj.flag("isError"))
        val text = resultObj.arrayAt("content")!!.first().let { (it as kotlinx.serialization.json.JsonObject).text("text")!! }
        assertTrue(text.contains("invalid_argument"))
        assertTrue(text.contains("非法模块路径"))
    }
}
