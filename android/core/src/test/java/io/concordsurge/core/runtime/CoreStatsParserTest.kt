package io.concordsurge.core.runtime

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CoreStatsParserTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun parsesMitmBudgetObjectsAndDnsCacheEntries() {
        val raw = json.parseToJsonElement(
            """
            {
              "rss": 36700160,
              "sharedIdleBytes": 1048576,
              "dns": {
                "mainCache": { "used": 128, "limit": 4096 },
                "cacheEntries": 256
              },
              "mitm": {
                "captureBytes": { "used": 2097152, "limit": 8388608 },
                "bodyBytes": { "used": 524288, "limit": 8388608 },
                "cachedLeafCount": 42,
                "cachedLeafDerBytes": 48000
              }
            }
            """.trimIndent(),
        ).jsonObject

        val snap = CoreStatsParser.toMemorySnapshot(
            stats = raw,
            corePssKb = 32768,
            corePrivateDirtyKb = 24576,
            activeConnections = 11,
            timestampMs = 123456L,
        )

        assertEquals(32768, snap.corePssKb)
        assertEquals(24576, snap.corePrivateDirtyKb)
        assertEquals(36_700_160L, snap.coreRssBytes)
        assertEquals(1_048_576L, snap.sharedIdleBytes)
        assertEquals(256L, snap.dnsCacheEntries)
        assertEquals(2_097_152L, snap.mitmCaptureBytes)
        assertEquals(8_388_608L, snap.mitmCaptureLimitBytes)
        assertEquals(524_288L, snap.mitmBodyPoolBytes)
        assertEquals(8_388_608L, snap.mitmBodyPoolLimitBytes)
        assertEquals(42L, snap.mitmCachedLeaves)
        assertEquals(11, snap.activeConnections)
    }

    @Test
    fun handlesNullMitmAndFallsBackToDnsMainCacheUsed() {
        val raw = json.parseToJsonElement(
            """
            {
              "rss": 20000000,
              "dns": {
                "mainCache": { "used": 77, "limit": 1024 }
              },
              "mitm": null
            }
            """.trimIndent(),
        ).jsonObject

        val parsed = CoreStatsParser.parse(raw)
        assertEquals(20_000_000L, parsed.rssBytes)
        assertEquals(77L, parsed.dnsCacheEntries)
        assertNull(parsed.mitmCaptureBytes)
        assertNull(parsed.mitmCaptureLimitBytes)
        assertNull(parsed.mitmBodyPoolBytes)
        assertNull(parsed.mitmBodyPoolLimitBytes)
    }
}
