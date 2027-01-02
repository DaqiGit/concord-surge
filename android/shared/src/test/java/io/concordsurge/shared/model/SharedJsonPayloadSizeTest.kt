package io.concordsurge.shared.model

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedJsonPayloadSizeTest {

    private val legacyCodec = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private fun buildSampleRequestPage(count: Int = 200): RequestPage {
        val items = List(count) { i ->
            val id = i + 1L
            val isActive = i < 40
            RequestRecord(
                id = id,
                startMs = 1_700_000_000_000L + id * 10L,
                network = "tcp",
                sourceIp = "172.19.0.1",
                sourcePort = 10000 + i,
                destinationIp = "93.184.216.${i % 255}",
                destinationPort = 443,
                host = "api-${i % 50}.example.com",
                inboundType = "tun",
                uid = 10000 + (i % 20),
                process = "com.example.app${i % 20}",
                chains = if (i % 5 == 0) listOf("DIRECT") else listOf("HK-01", "PROXY"),
                rule = if (i % 5 == 0) "GEOIP" else "MATCH",
                rulePayload = if (i % 5 == 0) "CN" else "",
                upload = if (i % 3 == 0) 0L else 1024L * (i + 1),
                download = if (i % 3 == 0) 0L else 4096L * (i + 1),
                mitm = false,
                mitmRefused = false,
                active = isActive,
                end = if (isActive) null else ConnectionEndInfo(reason = "finished", endedAt = 1_700_000_001_000L + id * 10L),
            )
        }
        return RequestPage(items = items, activeCount = 40, totalCount = count)
    }

    private fun buildSampleDnsPage(count: Int = 200): DnsPage {
        val items = List(count) { i ->
            DnsRecord(
                id = i + 1L,
                domain = "host-${i % 40}.example.net",
                qtype = if (i % 3 == 0) "AAAA" else "A",
                initiator = "app",
                upstream = "1.1.1.1",
                cached = i % 4 == 0,
                answers = listOf("198.51.100.${i % 255}"),
                rcode = "NOERROR",
                error = "",
                delayMs = if (i % 4 == 0) 0L else (i % 30 + 1).toLong(),
                timeMs = 1_700_000_000_000L + i * 5L,
            )
        }
        return DnsPage(items = items, totalCount = count)
    }

    private fun buildSamplePolicyStats(): PolicyStatsSnapshot {
        val exits = List(30) { i ->
            PolicyHitItem(
                name = when (i) {
                    0 -> "REJECT"
                    1 -> "DIRECT"
                    else -> "HK-Node-%02d".format(i)
                },
                category = when (i) {
                    0 -> PolicyCategory.REJECT
                    1 -> PolicyCategory.DIRECT
                    else -> PolicyCategory.PROXY
                },
                isGroup = false,
                hits = 100L - i,
                recentMinuteHits = if (i == 0) 25 else 0,
                peakPerMinute = if (i == 0) 35 else 0,
                activeCount = if (i < 5) 2 else 0,
                uploadBytes = if (i == 0) 0L else 1024L * i,
                downloadBytes = if (i == 0) 0L else 8192L * i,
                peakUploadBps = 0L,
                peakDownloadBps = 0L,
                lastHitMs = 1_700_000_000_000L,
                topHosts = List(10) { h ->
                    HitTargetItem(
                        key = "api-$h.example.com",
                        policy = "HK-Node-%02d".format(i),
                        hits = (10 - h).toLong(),
                        recentMinuteHits = 0,
                        lastHitMs = 1_700_000_000_000L,
                    )
                },
                topApps = List(5) { a ->
                    HitTargetItem(
                        key = "com.example.app$a",
                        uid = 10000 + a,
                        policy = "HK-Node-%02d".format(i),
                        hits = (5 - a).toLong(),
                        recentMinuteHits = 0,
                        lastHitMs = 1_700_000_000_000L,
                    )
                },
            )
        }
        return PolicyStatsSnapshot(
            sinceMs = 1_700_000_000_000L,
            totalHits = 2500L,
            rejectHits = 100L,
            rejectRecentMinute = 25,
            rejectPeakPerMinute = 35,
            directHits = 400L,
            proxyHits = 2000L,
            exitPolicies = exits,
            storms = listOf(
                StormAlert(
                    policy = "REJECT",
                    recentMinuteHits = 25,
                    peakPerMinute = 35,
                    topHost = "ads.example.com",
                    topHostRecentHits = 20,
                    severity = "medium",
                ),
            ),
        )
    }

    @Test
    fun omittingDefaultsShrinksIpcPayloadsSignificantlyWithLosslessRoundTrip() {
        val reqPage = buildSampleRequestPage(200)
        val reqLegacyBytes = legacyCodec.encodeToString(reqPage).toByteArray(Charsets.UTF_8).size
        val reqCompactJson = SharedJson.codec.encodeToString(reqPage)
        val reqCompactBytes = reqCompactJson.toByteArray(Charsets.UTF_8).size
        val reqReduction = 1.0 - (reqCompactBytes.toDouble() / reqLegacyBytes.toDouble())

        assertEquals(reqPage, SharedJson.codec.decodeFromString<RequestPage>(reqCompactJson))
        assertTrue(
            "Expected >= 30%% RequestPage payload reduction, got %.1f%% (%d -> %d B)"
                .format(reqReduction * 100.0, reqLegacyBytes, reqCompactBytes),
            reqReduction >= 0.30,
        )
        // 200 typical requests drop from >64 KiB pipe territory into inline Binder range!
        assertTrue(reqLegacyBytes > io.concordsurge.shared.ipc.LargeText.INLINE_LIMIT_BYTES)
        assertTrue(reqCompactBytes <= io.concordsurge.shared.ipc.LargeText.INLINE_LIMIT_BYTES)

        val stats = buildSamplePolicyStats()
        val statsLegacyBytes = legacyCodec.encodeToString(stats).toByteArray(Charsets.UTF_8).size
        val statsCompactJson = SharedJson.codec.encodeToString(stats)
        val statsCompactBytes = statsCompactJson.toByteArray(Charsets.UTF_8).size
        val statsReduction = 1.0 - (statsCompactBytes.toDouble() / statsLegacyBytes.toDouble())

        assertEquals(stats, SharedJson.codec.decodeFromString<PolicyStatsSnapshot>(statsCompactJson))
        assertTrue(
            "Expected >= 20%% full PolicyStatsSnapshot payload reduction, got %.1f%% (%d -> %d B)"
                .format(statsReduction * 100.0, statsLegacyBytes, statsCompactBytes),
            statsReduction >= 0.20,
        )

        val summaryStats = stats.copy(
            exitPolicies = stats.exitPolicies.map { it.copy(topHosts = emptyList(), topApps = emptyList()) },
            groupPolicies = emptyList(),
            hotRejectTargets = emptyList(),
            hotRejectApps = emptyList(),
            hotDnsDomains = emptyList(),
        )
        val summaryLegacyBytes = legacyCodec.encodeToString(summaryStats).toByteArray(Charsets.UTF_8).size
        val summaryCompactJson = SharedJson.codec.encodeToString(summaryStats)
        val summaryCompactBytes = summaryCompactJson.toByteArray(Charsets.UTF_8).size
        val summaryReduction = 1.0 - (summaryCompactBytes.toDouble() / summaryLegacyBytes.toDouble())

        assertEquals(summaryStats, SharedJson.codec.decodeFromString<PolicyStatsSnapshot>(summaryCompactJson))
        assertTrue(
            "Expected >= 45%% summary PolicyStatsSnapshot payload reduction, got %.1f%% (%d -> %d B)"
                .format(summaryReduction * 100.0, summaryLegacyBytes, summaryCompactBytes),
            summaryReduction >= 0.45,
        )

        val dnsPage = buildSampleDnsPage(200)
        val dnsLegacyBytes = legacyCodec.encodeToString(dnsPage).toByteArray(Charsets.UTF_8).size
        val dnsCompactJson = SharedJson.codec.encodeToString(dnsPage)
        val dnsCompactBytes = dnsCompactJson.toByteArray(Charsets.UTF_8).size
        val dnsReduction = 1.0 - (dnsCompactBytes.toDouble() / dnsLegacyBytes.toDouble())
        assertEquals(dnsPage, SharedJson.codec.decodeFromString<DnsPage>(dnsCompactJson))
        assertTrue(
            "Expected >= 25%% DnsPage payload reduction, got %.1f%% (%d -> %d B)"
                .format(dnsReduction * 100.0, dnsLegacyBytes, dnsCompactBytes),
            dnsReduction >= 0.25,
        )

        println(
            "SharedJson reduction: RequestPage=%d->%d B (-%.1f%%), PolicyStatsFull=%d->%d B (-%.1f%%), PolicyStatsSummary=%d->%d B (-%.1f%%), DnsPage=%d->%d B (-%.1f%%)".format(
                reqLegacyBytes,
                reqCompactBytes,
                reqReduction * 100.0,
                statsLegacyBytes,
                statsCompactBytes,
                statsReduction * 100.0,
                summaryLegacyBytes,
                summaryCompactBytes,
                summaryReduction * 100.0,
                dnsLegacyBytes,
                dnsCompactBytes,
                dnsReduction * 100.0,
            ),
        )
    }

    @Test
    fun defaultAndCustomModelsRoundTripLosslesslyWithoutEncodeDefaults() {
        val models = listOf(
            CoreStatus() to SharedJson.codec.decodeFromString<CoreStatus>(SharedJson.codec.encodeToString(CoreStatus())),
            CoreSettings() to SharedJson.codec.decodeFromString<CoreSettings>(SharedJson.codec.encodeToString(CoreSettings())),
            TrafficSnapshot() to SharedJson.codec.decodeFromString<TrafficSnapshot>(SharedJson.codec.encodeToString(TrafficSnapshot())),
            RequestRecord(id = 42L, startMs = 1000L) to SharedJson.codec.decodeFromString<RequestRecord>(
                SharedJson.codec.encodeToString(RequestRecord(id = 42L, startMs = 1000L)),
            ),
            DnsRecord() to SharedJson.codec.decodeFromString<DnsRecord>(SharedJson.codec.encodeToString(DnsRecord())),
            PolicyStatsSnapshot() to SharedJson.codec.decodeFromString<PolicyStatsSnapshot>(
                SharedJson.codec.encodeToString(PolicyStatsSnapshot()),
            ),
            ProxyOverview() to SharedJson.codec.decodeFromString<ProxyOverview>(SharedJson.codec.encodeToString(ProxyOverview())),
            SettingsState() to SharedJson.codec.decodeFromString<SettingsState>(SharedJson.codec.encodeToString(SettingsState())),
            LogPage() to SharedJson.codec.decodeFromString<LogPage>(SharedJson.codec.encodeToString(LogPage())),
        )
        for ((expected, actual) in models) {
            assertEquals(expected, actual)
        }

        // Verify non-default settings round-trip cleanly too.
        val customSettings = CoreSettings(
            memoryBudget = MemoryBudget.CAPTURE,
            maxRequests = 2000,
            maxDns = 1000,
            perApp = PerAppConfig(PerAppMode.BYPASS_SELECTED, listOf("com.foo", "com.bar")),
            modeOverride = ProxyMode.GLOBAL,
            modeOverrideProfileId = "p_1",
            ipv6Mode = Ipv6Mode.FORCE_OFF,
            mitmCapture = true,
            themeMode = ThemeMode.DARK,
            themePalette = ThemePalette.MOSS,
        )
        val encoded = SharedJson.codec.encodeToString(customSettings)
        assertEquals(customSettings, SharedJson.codec.decodeFromString<CoreSettings>(encoded))
    }

    @Test
    fun requestRecordIsFailedCoversAllEndReasonsWithoutRegressions() {
        fun rec(reason: String?, network: String = "tcp", exit: String = "HK-01", failure: ConnectionFailureInfo? = null) =
            RequestRecord(
                id = 1L,
                startMs = 100L,
                network = network,
                chains = listOf(exit),
                active = false,
                failure = failure,
                end = reason?.let { ConnectionEndInfo(reason = it, endedAt = 200L) },
            )

        assertTrue(rec("failed").isFailed)
        assertTrue(rec("reset").isFailed)
        assertTrue(rec("error").isFailed)
        assertTrue(rec("timeout", network = "tcp").isFailed)
        assertFalse(rec("timeout", network = "udp").isFailed)
        assertFalse(rec("finished").isFailed)
        assertFalse(rec("remote").isFailed)
        assertFalse(rec("core").isFailed)
        assertFalse(rec(null).isFailed)
        assertTrue(rec(null, failure = ConnectionFailureInfo(kind = "dns")).isFailed)
        assertFalse(rec("failed", exit = "REJECT").isFailed)
        assertFalse(rec("error", exit = "REJECT-DROP", failure = ConnectionFailureInfo(kind = "refused")).isFailed)
    }
}
