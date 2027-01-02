package io.concordsurge.shared.model

import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Test

class UsageStatsModelsTest {

    @Test
    fun roundTripsUsageStatsReportAndComputesTotals() {
        val report = UsageStatsReport(
            days = 7,
            generatedAtMs = 1_750_000_000_000L,
            totalUpBytes = 1024L,
            totalDownBytes = 4096L,
            proxyBytes = 4000L,
            directBytes = 1120L,
            totalConnections = 12L,
            daily = listOf(
                UsageDailyPoint(
                    dayEpoch = 20_250L,
                    proxyUpBytes = 800L,
                    proxyDownBytes = 3200L,
                    directUpBytes = 224L,
                    directDownBytes = 896L,
                    connections = 12L,
                ),
            ),
            topApps = listOf(
                UsageRankItem("com.example.app", upBytes = 1024L, downBytes = 4096L, proxyBytes = 4000L, directBytes = 1120L, connections = 12L),
            ),
            topDomains = listOf(
                UsageRankItem("example.com", upBytes = 1024L, downBytes = 4096L, proxyBytes = 4000L, directBytes = 1120L, connections = 12L),
            ),
            topNodes = listOf(
                UsageRankItem("HK-01", upBytes = 800L, downBytes = 3200L, proxyBytes = 4000L, directBytes = 0L, connections = 8L),
            ),
        )

        val encoded = SharedJson.codec.encodeToString(report)
        val decoded = SharedJson.codec.decodeFromString<UsageStatsReport>(encoded)
        assertEquals(report, decoded)
        assertEquals(5120L, decoded.totalBytes)
        assertEquals(4000L, decoded.daily.first().proxyBytes)
        assertEquals(1120L, decoded.daily.first().directBytes)
        assertEquals(5120L, decoded.daily.first().totalBytes)
        assertEquals(5120L, decoded.topApps.first().totalBytes)
    }
}
