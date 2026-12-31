package io.concordsurge.core.mitm

import io.concordsurge.shared.model.MitmModuleArgumentKind
import io.concordsurge.shared.model.MitmModuleArgumentSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MitmModuleArgumentsTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun parsesReadModuleArgumentsJsonAcrossTextNumberSwitchAndSelect() {
        val raw = """
            {
              "format": "loon",
              "meta": {
                "name": "Demo Module",
                "argumentsDesc": "Adjust module behavior as needed."
              },
              "arguments": [
                {
                  "name": "api_host",
                  "kind": { "type": "text" },
                  "number": false,
                  "default": "api.example.com",
                  "label": "API 主机",
                  "desc": "自定义后端域名",
                  "line": 5
                },
                {
                  "name": "timeout_sec",
                  "kind": { "type": "text" },
                  "number": true,
                  "default": "15",
                  "label": null,
                  "desc": "请求超时秒数",
                  "line": 6
                },
                {
                  "name": "block_ads",
                  "kind": { "type": "switch" },
                  "number": false,
                  "default": "TRUE",
                  "label": "拦截广告",
                  "desc": null,
                  "line": 7
                },
                {
                  "name": "quality",
                  "kind": { "type": "select", "options": ["low", "medium", "high"] },
                  "number": false,
                  "default": "medium",
                  "label": "画质",
                  "desc": "选择默认清晰度",
                  "line": 8
                }
              ]
            }
        """.trimIndent()

        val parsed = MitmModuleArguments.parseReadModuleResponse(json.parseToJsonElement(raw).jsonObject)
        assertEquals("Adjust module behavior as needed.", parsed.argumentsDesc)
        assertEquals(4, parsed.specs.size)

        val host = parsed.specs[0]
        assertEquals("api_host", host.name)
        assertEquals(MitmModuleArgumentKind.TEXT, host.kind)
        assertFalse(host.number)
        assertEquals("api.example.com", host.defaultValue)
        assertEquals("API 主机", host.displayLabel)
        assertEquals("自定义后端域名", host.desc)

        val timeout = parsed.specs[1]
        assertEquals("timeout_sec", timeout.name)
        assertEquals(MitmModuleArgumentKind.TEXT, timeout.kind)
        assertTrue(timeout.number)
        assertEquals("15", timeout.defaultValue)
        assertNull(timeout.label)
        assertEquals("timeout_sec", timeout.displayLabel)

        val blockAds = parsed.specs[2]
        assertEquals(MitmModuleArgumentKind.SWITCH, blockAds.kind)
        assertEquals("true", blockAds.defaultValue)

        val quality = parsed.specs[3]
        assertEquals(MitmModuleArgumentKind.SELECT, quality.kind)
        assertEquals(listOf("low", "medium", "high"), quality.options)
        assertEquals("medium", quality.defaultValue)
    }

    @Test
    fun buildOverridesToSaveOmitsDefaultsNormalizesSwitchAndValidatesNumbersAndSelect() {
        val specs = listOf(
            MitmModuleArgumentSpec("host", MitmModuleArgumentKind.TEXT, defaultValue = "a.com"),
            MitmModuleArgumentSpec("retries", MitmModuleArgumentKind.TEXT, number = true, defaultValue = "3"),
            MitmModuleArgumentSpec("enabled", MitmModuleArgumentKind.SWITCH, defaultValue = "false"),
            MitmModuleArgumentSpec("mode", MitmModuleArgumentKind.SELECT, options = listOf("fast", "safe"), defaultValue = "fast"),
        )

        // All equal to defaults -> empty overrides map.
        val allDefault = MitmModuleArguments.buildOverridesToSave(
            specs,
            mapOf("host" to "a.com", "retries" to "3", "enabled" to "FALSE", "mode" to "fast"),
        )
        assertTrue(allDefault.isEmpty())

        // Only non-default values are persisted, with normalized switch & trimmed number.
        val custom = MitmModuleArguments.buildOverridesToSave(
            specs,
            mapOf("host" to "b.com", "retries" to " 5 ", "enabled" to "True", "mode" to "safe"),
        )
        assertEquals(
            mapOf("host" to "b.com", "retries" to "5", "enabled" to "true", "mode" to "safe"),
            custom,
        )

        // Invalid number rejected.
        try {
            MitmModuleArguments.buildOverridesToSave(specs, mapOf("retries" to "not-a-number"))
            fail("Expected IllegalArgumentException for invalid number")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        // Invalid select option rejected.
        try {
            MitmModuleArguments.buildOverridesToSave(specs, mapOf("mode" to "removed-option"))
            fail("Expected IllegalArgumentException for invalid select option")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun reconcileArgumentsPreservesValidOldValuesAndDropsRemovedOrInvalidOnes() {
        val updatedSpecs = listOf(
            MitmModuleArgumentSpec("host", MitmModuleArgumentKind.TEXT, defaultValue = "new-default.com"),
            MitmModuleArgumentSpec("count", MitmModuleArgumentKind.TEXT, number = true, defaultValue = "10"),
            MitmModuleArgumentSpec("keep_switch", MitmModuleArgumentKind.SWITCH, defaultValue = "false"),
            MitmModuleArgumentSpec("bad_switch", MitmModuleArgumentKind.SWITCH, defaultValue = "true"),
            MitmModuleArgumentSpec("region", MitmModuleArgumentKind.SELECT, options = listOf("hk", "jp"), defaultValue = "hk"),
            MitmModuleArgumentSpec("tier", MitmModuleArgumentKind.SELECT, options = listOf("std", "pro"), defaultValue = "std"),
            MitmModuleArgumentSpec("matched_new_default", MitmModuleArgumentKind.TEXT, defaultValue = "v2"),
        )

        val previousArgs = mapOf(
            "host" to "custom.com",                 // valid text -> kept
            "count" to "25",                        // valid number -> kept
            "keep_switch" to "TRUE",                // valid switch (mixed case) -> normalized to "true"
            "bad_switch" to "maybe",                // invalid switch -> dropped (falls back to default)
            "region" to "us",                       // removed select option -> dropped (falls back to default)
            "tier" to "pro",                        // still valid select option -> kept
            "matched_new_default" to "v2",          // now equals new default -> cleaned up
            "obsolete_param" to "old-value",        // removed parameter -> dropped
        )

        val reconciled = MitmModuleArguments.reconcileArguments(updatedSpecs, previousArgs)
        assertEquals(
            mapOf(
                "host" to "custom.com",
                "count" to "25",
                "keep_switch" to "true",
                "tier" to "pro",
            ),
            reconciled,
        )

        // Effective value falls back cleanly for invalid/removed options.
        assertEquals("hk", MitmModuleArguments.effectiveValue(updatedSpecs[4], mapOf("region" to "us")))
        assertEquals("pro", MitmModuleArguments.effectiveValue(updatedSpecs[5], reconciled))
    }
}
