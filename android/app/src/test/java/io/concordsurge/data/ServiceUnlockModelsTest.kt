package io.concordsurge.data

import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceUnlockModelsTest {

    @Test
    fun catalogContainsAllThirteenBuiltInServices() {
        val expected = setOf(
            "chatgpt",
            "claude",
            "gemini",
            "netflix",
            "disney-plus",
            "youtube",
            "tiktok",
            "spotify",
            "google",
            "github",
            "prime-video",
            "discord",
            "bilibili",
        )
        assertEquals(13, ServiceUnlockCatalog.ALL_SERVICES.size)
        assertEquals(expected, ServiceUnlockCatalog.DEFAULT_SERVICE_IDS.toSet())
    }

    @Test
    fun buildsProbeServicesParams() {
        val params = ServiceUnlockParser.buildProbeServicesParams(
            proxy = "JP-Tokyo-01",
            names = listOf("chatgpt", "netflix", "chatgpt"),
            timeoutMs = 12_000,
        )
        assertEquals("JP-Tokyo-01", params["proxy"]?.jsonPrimitive?.content)
        assertEquals(12_000, params["timeout"]?.jsonPrimitive?.intOrNull)
        val names = params["names"]?.jsonArray?.map { it.jsonPrimitive.content }
        assertEquals(listOf("chatgpt", "netflix"), names)
    }

    @Test
    fun parsesProbeServicesResultAndOrdersCanonically() {
        val raw = """
            {
              "items": [
                {
                  "name": "netflix",
                  "status": "originals-only",
                  "region": "JP",
                  "ip": "203.0.113.10",
                  "delay": 185,
                  "chains": ["JP-Tokyo-01"],
                  "checkedAt": 1735776000000,
                  "epoch": 1,
                  "version": 1
                },
                {
                  "name": "chatgpt",
                  "status": "available",
                  "region": "US",
                  "ip": "198.51.100.5",
                  "delay": 95,
                  "chains": ["AI", "JP-Tokyo-01"],
                  "checkedAt": 1735776000000,
                  "epoch": 1,
                  "version": 1
                },
                {
                  "name": "disney-plus",
                  "status": "unsupported-region",
                  "region": "HK",
                  "delay": 210,
                  "chains": ["JP-Tokyo-01"],
                  "error": "region blocked",
                  "checkedAt": 1735776000000,
                  "epoch": 1,
                  "version": 1
                }
              ]
            }
        """.trimIndent()

        val items = ServiceUnlockParser.parseProbeServicesResult(raw)
        assertEquals(3, items.size)

        // Canonical catalog order: chatgpt before netflix before disney-plus
        assertEquals("chatgpt", items[0].name)
        assertEquals("ChatGPT", items[0].displayName)
        assertEquals("可用", items[0].statusLabel)
        assertEquals(ServiceUnlockSeverity.AVAILABLE, items[0].severity)
        assertEquals("US", items[0].region)
        assertEquals("198.51.100.5", items[0].ip)
        assertEquals(95L, items[0].delayMs)
        assertEquals(listOf("AI", "JP-Tokyo-01"), items[0].chains)
        assertNull(items[0].error)

        assertEquals("netflix", items[1].name)
        assertEquals("Netflix", items[1].displayName)
        assertEquals("仅自制剧", items[1].statusLabel)
        assertEquals(ServiceUnlockSeverity.RESTRICTED, items[1].severity)
        assertEquals("JP", items[1].region)

        assertEquals("disney-plus", items[2].name)
        assertEquals("Disney+", items[2].displayName)
        assertEquals("不支持地区", items[2].statusLabel)
        assertEquals(ServiceUnlockSeverity.BLOCKED, items[2].severity)
        assertEquals("region blocked", items[2].error)
    }

    @Test
    fun classifiesStatusesIntoDesignColorTiers() {
        assertEquals(ServiceUnlockSeverity.AVAILABLE, ServiceUnlockParser.classifyStatus("available").second)
        assertEquals(ServiceUnlockSeverity.RESTRICTED, ServiceUnlockParser.classifyStatus("originals-only").second)
        assertEquals(ServiceUnlockSeverity.RESTRICTED, ServiceUnlockParser.classifyStatus("web-only").second)
        assertEquals(ServiceUnlockSeverity.RESTRICTED, ServiceUnlockParser.classifyStatus("captcha").second)
        assertEquals(ServiceUnlockSeverity.BLOCKED, ServiceUnlockParser.classifyStatus("unsupported-region").second)
        assertEquals(ServiceUnlockSeverity.BLOCKED, ServiceUnlockParser.classifyStatus("disallowed-isp").second)
        assertEquals(ServiceUnlockSeverity.BLOCKED, ServiceUnlockParser.classifyStatus("blocked").second)
        assertEquals(ServiceUnlockSeverity.BLOCKED, ServiceUnlockParser.classifyStatus("timeout").second)
        assertEquals(ServiceUnlockSeverity.BLOCKED, ServiceUnlockParser.classifyStatus("failed").second)
        assertEquals(ServiceUnlockSeverity.BLOCKED, ServiceUnlockParser.classifyStatus("", error = "eof").second)
        assertEquals(ServiceUnlockSeverity.UNKNOWN, ServiceUnlockParser.classifyStatus("").second)
        assertTrue(ServiceUnlockParser.classifyStatus("custom-limited").second == ServiceUnlockSeverity.RESTRICTED)
    }
}
