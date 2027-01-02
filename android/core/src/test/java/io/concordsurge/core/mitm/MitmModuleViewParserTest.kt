package io.concordsurge.core.mitm

import io.concordsurge.core.controller.TemporaryRules
import io.concordsurge.shared.model.MitmScriptKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MitmModuleViewParserTest {

    @Test
    fun parsesFullMitmModuleViewAndMergesLiveModuleStatus() {
        val viewJson = """
            {
              "format": "surge",
              "meta": {
                "name": "AdGuard Plus",
                "desc": "Blocks ads",
                "author": "Tester",
                "category": "去广告",
                "homepage": "https://example.com",
                "system": "iOS",
                "requirement": "CORE_VERSION>=1",
                "argumentsDesc": "Toggle features"
              },
              "arguments": [],
              "resources": [
                { "url": "https://example.com/ad.js", "kind": "script", "lines": [12] }
              ],
              "declaredScripts": [12],
              "asksConsent": true,
              "issues": {
                "url-rewrite": [
                  { "index": 8, "kind": "syntax", "message": "bad regex" }
                ]
              },
              "views": {
                "hostname": [
                  {
                    "index": 4,
                    "view": {
                      "type": "hosts",
                      "entries": [
                        { "pattern": "*.ads.example.com", "exclude": false },
                        { "pattern": "safe.ads.example.com", "exclude": true }
                      ]
                    }
                  }
                ],
                "url-rewrite": [
                  {
                    "index": 7,
                    "view": {
                      "type": "urlRewrite",
                      "pattern": "^https://ads\\.example\\.com/",
                      "action": "reject"
                    }
                  }
                ],
                "script": [
                  {
                    "index": 12,
                    "view": {
                      "type": "script",
                      "name": "clean-feed",
                      "kind": "httpResponse",
                      "path": "https://example.com/ad.js",
                      "pattern": "^https://api\\.example\\.com/feed",
                      "requiresBody": true,
                      "binaryBody": false,
                      "timeoutMs": 5000
                    }
                  },
                  {
                    "index": 15,
                    "view": {
                      "type": "script",
                      "name": "daily-job",
                      "kind": "cron",
                      "path": "https://example.com/cron.js",
                      "cronexp": "0 8 * * *",
                      "requiresBody": false,
                      "binaryBody": false,
                      "timeoutMs": 10000
                    }
                  }
                ]
              },
              "rules": [
                {
                  "line": 20,
                  "rule": "DOMAIN-SUFFIX,doubleclick.net",
                  "policy": { "builtin": "REJECT" },
                  "noResolve": false,
                  "extendedMatching": true
                }
              ],
              "ruleSets": [],
              "network": {},
              "ignored": [
                {
                  "line": 25,
                  "text": "DEVICE-NAME,iPhone,DIRECT",
                  "reason": "deviceRule",
                  "detail": null
                }
              ]
            }
        """.trimIndent()

        val statusJson = """
            {
              "name": "AdGuard Plus",
              "enabled": true,
              "inForce": true,
              "resources": [
                {
                  "url": "https://example.com/ad.js",
                  "kind": "script",
                  "lines": [12],
                  "file": "resources/ad.js",
                  "state": "ok"
                },
                {
                  "url": "https://example.com/cron.js",
                  "kind": "script",
                  "lines": [15],
                  "state": "failed",
                  "error": { "message": "HTTP 404" }
                }
              ],
              "refusedRules": [
                { "line": 21, "rule": "DOMAIN,foo.com", "policy": "MissingGroup", "reason": "unmapped" }
              ],
              "hostNetwork": {}
            }
        """.trimIndent()

        val viewObj = Json.parseToJsonElement(viewJson).jsonObject
        val statusObj = Json.parseToJsonElement(statusJson).jsonObject

        val parsed = MitmModuleViewParser.parseModuleView("AdGuard Plus", viewObj, statusObj)

        assertEquals("surge", parsed.format)
        assertEquals("去广告", parsed.category)
        assertTrue(parsed.asksConsent)
        assertTrue(parsed.inForce)
        assertEquals(listOf("*.ads.example.com", "-safe.ads.example.com"), parsed.hostnames)
        assertEquals(1, parsed.rewrites.size)
        assertEquals("url-rewrite", parsed.rewrites[0].section)
        assertEquals(2, parsed.scripts.size)
        assertEquals("clean-feed", parsed.scripts[0].name)
        assertEquals(MitmScriptKind.HTTP_RESPONSE, parsed.scripts[0].kind)
        assertTrue(parsed.scripts[0].requiresBody)
        assertEquals(MitmScriptKind.CRON, parsed.scripts[1].kind)
        assertEquals("0 8 * * *", parsed.scripts[1].cronexp)
        assertTrue(parsed.scripts[1].kind.canRunManually)
        assertEquals(1, parsed.rules.size)
        assertEquals("REJECT", parsed.rules[0].policy)
        assertEquals(1, parsed.ignored.size)
        assertEquals("仅 Apple 设备可用的规则", parsed.ignored[0].reasonLabel)
        assertEquals(1, parsed.issues.size)
        assertEquals("bad regex", parsed.issues[0].message)
        assertEquals(2, parsed.resources.size)
        assertEquals("ok", parsed.resources[0].state)
        assertEquals("failed", parsed.resources[1].state)
        assertEquals("HTTP 404", parsed.resources[1].error)
        assertEquals(1, parsed.refusedRules.size)
    }

    @Test
    fun parsesFallbackScriptLinesAndValidateIssues() {
        val scripts = MitmModuleViewParser.parseFallbackScriptLines(
            lines = listOf(
                "checkin = type=cron, cronexp=\"0 9 * * *\", script-path=https://example.com/checkin.js, timeout=15",
                "req-mod = type=http-request, pattern=^https://api\\.example\\.com, requires-body=1, script-path=local.js",
            ),
            source = "default.yaml",
        )
        assertEquals(2, scripts.size)
        assertEquals("checkin", scripts[0].name)
        assertEquals(MitmScriptKind.CRON, scripts[0].kind)
        assertEquals("0 9 * * *", scripts[0].cronexp)
        assertEquals(15_000L, scripts[0].timeoutMs)

        assertEquals("req-mod", scripts[1].name)
        assertEquals(MitmScriptKind.HTTP_REQUEST, scripts[1].kind)
        assertTrue(scripts[1].requiresBody)

        val validateObj = Json.parseToJsonElement(
            """
            {
              "issues": {
                "map-local": [
                  { "index": 0, "kind": "pattern", "message": "unclosed regex group" }
                ]
              },
              "views": {}
            }
            """.trimIndent(),
        ).jsonObject
        val out = MitmModuleViewParser.parseValidateResult(validateObj)
        assertEquals(1, out.issues.size)
        assertEquals("map-local", out.issues[0].section)
        assertEquals(0, out.issues[0].index)
        assertEquals("unclosed regex group", out.issues[0].message)
    }

    @Test
    fun temporaryRulesAddRemoveAndDeduplicateProperly() {
        val initial = emptyList<String>()
        val afterAdd1 = TemporaryRules.add(initial, listOf("DOMAIN,a.example.com,DIRECT"), null)
        assertEquals(listOf("DOMAIN,a.example.com,DIRECT"), afterAdd1)

        val afterAdd2 = TemporaryRules.add(afterAdd1, listOf("DOMAIN-SUFFIX,ads.com,REJECT-DROP"), null)
        assertEquals(
            listOf("DOMAIN-SUFFIX,ads.com,REJECT-DROP", "DOMAIN,a.example.com,DIRECT"),
            afterAdd2,
        )

        // Adding duplicate does not duplicate entry
        val afterDup = TemporaryRules.add(afterAdd2, listOf("DOMAIN,a.example.com,DIRECT"), null)
        assertEquals(afterAdd2, afterDup)

        // Removing single rule leaves others intact
        val afterRemove = TemporaryRules.remove(afterAdd2, listOf("DOMAIN,a.example.com,DIRECT"))
        assertEquals(listOf("DOMAIN-SUFFIX,ads.com,REJECT-DROP"), afterRemove)
    }

    @Test
    fun parseModuleViewFailsClosedWhenAsksConsentIsMissingOrWrongType() {
        val cases = listOf(
            """{"format":"surge","meta":{},"views":{}}""",
            """{"format":"surge","meta":{},"asksConsent":null,"views":{}}""",
            """{"format":"surge","meta":{},"asksConsent":"false","views":{}}""",
            """{"format":"surge","meta":{},"asksConsent":0,"views":{}}""",
            """{"format":"surge","meta":{},"asksConsent":{},"views":{}}""",
        )
        for (raw in cases) {
            val obj = Json.parseToJsonElement(raw).jsonObject
            val parsed = MitmModuleViewParser.parseModuleView("mod-x", obj)
            assertTrue("Expected error for invalid asksConsent payload: $raw", !parsed.error.isNullOrBlank())
        }
    }

    @Test
    fun parseValidateResultFailsClosedOnMissingOrMalformedIssuesStructure() {
        val malformedPayloads = listOf(
            """{}""",
            """{"issues":null}""",
            """{"issues":[]}""",
            """{"issues":{"url-rewrite":"not-an-array"}}""",
            """{"issues":{"url-rewrite":[123]}}""",
            """{"issues":{"url-rewrite":[{"index":"0","kind":"syntax","message":"bad"}]}}""",
        )
        for (raw in malformedPayloads) {
            val obj = Json.parseToJsonElement(raw).jsonObject
            val out = MitmModuleViewParser.parseValidateResult(obj)
            assertTrue("Expected error for malformed mitm.validate response: $raw", !out.error.isNullOrBlank())
            assertTrue("Expected !isValid for malformed mitm.validate response: $raw", !out.isValid)
        }

        val validEmpty = MitmModuleViewParser.parseValidateResult(Json.parseToJsonElement("""{"issues":{}}""").jsonObject)
        assertTrue(validEmpty.isValid)
    }
}
