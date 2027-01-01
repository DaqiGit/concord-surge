package io.concordsurge.shared.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestRecordTest {

    private fun closed(reason: String, network: String = "tcp", exit: String = "HK") = RequestRecord(
        id = 1,
        startMs = 1_045,
        network = network,
        chains = listOf(exit),
        active = false,
        timing = ConnectionTiming(accepted = 1_000),
        end = ConnectionEndInfo(reason = reason, endedAt = 1_049),
    )

    @Test
    fun theDurationIncludesTheDial() {
        val record = closed("finished")
        assertEquals(1_000L, record.beganMs)
        assertEquals(49L, record.durationMs(nowMs = 9_999))
        assertEquals(500L, record.copy(active = true, end = null).durationMs(nowMs = 1_500))
        assertEquals(4L, record.copy(timing = null).durationMs(nowMs = 9_999))
        assertNull(record.copy(end = null).durationMs(nowMs = 9_999))
    }

    @Test
    fun aRejectedRequestIsNoFailure() {
        val record = closed("error", exit = "REJECT")
        assertFalse(record.isFailed)
        assertEquals("已拒绝", record.statusLabel)
        assertTrue(closed("error").isFailed)
    }

    @Test
    fun onlyUdpMayEndByGoingIdle() {
        assertFalse(closed("timeout", network = "udp").isFailed)
        assertEquals("已完成", closed("timeout", network = "udp").statusLabel)
        assertTrue(closed("timeout").isFailed)
    }

    @Test
    fun aFailedDialNamesItsCause() {
        val record = closed("failed").copy(failure = ConnectionFailureInfo(kind = "dns"))
        assertTrue(record.isFailed)
        assertEquals("DNS 失败", record.statusLabel)
    }

    @Test
    fun resetAfterBidirectionalTrafficIsNotFailureButKeepsResetLabel() {
        val noTraffic = closed("reset").copy(upload = 0L, download = 0L)
        assertTrue(noTraffic.isFailed)
        assertEquals("连接被重置", noTraffic.statusLabel)

        val uploadOnly = closed("reset").copy(upload = 392L, download = 0L)
        assertTrue(uploadOnly.isFailed)
        assertEquals("连接被重置", uploadOnly.statusLabel)

        val downloadOnly = closed("reset").copy(upload = 0L, download = 100L)
        assertTrue(downloadOnly.isFailed)
        assertEquals("连接被重置", downloadOnly.statusLabel)

        val bidirectional = closed("reset").copy(upload = 1024L, download = 4096L)
        assertFalse(bidirectional.isFailed)
        assertEquals("连接被重置", bidirectional.statusLabel)

        val withFailure = closed("reset").copy(
            upload = 1024L,
            download = 4096L,
            failure = ConnectionFailureInfo(kind = "handshake"),
        )
        assertTrue(withFailure.isFailed)
    }

    @Test
    fun displayProtocolDistinguishesPlainHttpMitmFromHttps() {
        val httpMitmPort80 = RequestRecord(
            id = 1,
            startMs = 100,
            network = "tcp",
            destinationPort = 80,
            mitm = true,
            timing = ConnectionTiming(accepted = 100, tls = 120),
        )
        assertEquals("HTTP", httpMitmPort80.displayProtocol)

        val httpMitmPort8080 = httpMitmPort80.copy(destinationPort = 8080)
        assertEquals("HTTP", httpMitmPort8080.displayProtocol)

        val httpsMitmPort8443Decrypted = httpMitmPort80.copy(
            destinationPort = 8443,
            timing = ConnectionTiming(accepted = 100, tls = 120, decrypted = 140),
        )
        assertEquals("HTTPS", httpsMitmPort8443Decrypted.displayProtocol)

        val httpsMitmPort8443TargetTls = httpMitmPort80.copy(
            destinationPort = 8443,
            timing = ConnectionTiming(accepted = 100, targetTls = 135),
        )
        assertEquals("HTTPS", httpsMitmPort8443TargetTls.displayProtocol)

        val httpsMitmPort443 = httpMitmPort80.copy(destinationPort = 443)
        assertEquals("HTTPS", httpsMitmPort443.displayProtocol)

        val quic = httpMitmPort80.copy(network = "udp", destinationPort = 443, mitm = false)
        assertEquals("QUIC", quic.displayProtocol)
    }

    @Test
    fun rejectDropActiveStateIsDroppingAndNotEffectiveActive() {
        val dropping = RequestRecord(
            id = 1,
            startMs = 100,
            chains = listOf("REJECT-DROP"),
            active = true,
        )
        assertTrue(dropping.isReject)
        assertTrue(dropping.isRejectDrop)
        assertTrue(dropping.isDropping)
        assertFalse(dropping.isEffectiveActive)
        assertEquals("丢弃中", dropping.statusLabel)

        val finishedDrop = dropping.copy(active = false, end = ConnectionEndInfo(reason = "timeout", endedAt = 500))
        assertTrue(finishedDrop.isRejectDrop)
        assertFalse(finishedDrop.isDropping)
        assertFalse(finishedDrop.isEffectiveActive)
        assertEquals("已拒绝", finishedDrop.statusLabel)

        val normalActive = RequestRecord(id = 2, startMs = 100, chains = listOf("HK"), active = true)
        assertFalse(normalActive.isDropping)
        assertTrue(normalActive.isEffectiveActive)
        assertEquals("活跃中", normalActive.statusLabel)
    }

    @Test
    fun filterSpecRoundTripsWithBackwardCompatibility() {
        assertEquals("ACTIVE", RequestFilterMode.encodeFilterSpec(RequestFilterMode.ACTIVE))
        assertEquals(
            RequestFilterMode.ACTIVE to emptySet<RequestFilterMode>(),
            RequestFilterMode.decodeFilterSpec("ACTIVE"),
        )
        val encoded = RequestFilterMode.encodeFilterSpec(
            RequestFilterMode.ALL,
            setOf(RequestFilterMode.REJECT, RequestFilterMode.DIRECT, RequestFilterMode.ALL),
        )
        assertEquals("ALL!REJECT,DIRECT", encoded)
        assertEquals(
            RequestFilterMode.ALL to setOf(RequestFilterMode.REJECT, RequestFilterMode.DIRECT),
            RequestFilterMode.decodeFilterSpec(encoded),
        )
    }

    @Test
    fun requestRecordJsonDefaultsCollapsedCountToOneWhenOmitted() {
        val legacyJson = """
            {
              "id": 42,
              "startMs": 1700000000000,
              "network": "tcp",
              "destinationPort": 443,
              "host": "sdkconfig.ad.xiaomi.com",
              "chains": ["REJECT-DROP"],
              "active": false
            }
        """.trimIndent()
        val decoded = SharedJson.codec.decodeFromString<RequestRecord>(legacyJson)
        assertEquals(42L, decoded.id)
        assertEquals(1, decoded.collapsedCount)
        assertEquals(0L, decoded.collapsedSinceMs)
        assertTrue(decoded.isRejectDrop)

        val encoded = SharedJson.codec.encodeToString(
            RequestRecord.serializer(),
            decoded.copy(collapsedCount = 7, collapsedSinceMs = 1_699_999_800_000L),
        )
        val roundTripped = SharedJson.codec.decodeFromString<RequestRecord>(encoded)
        assertEquals(7, roundTripped.collapsedCount)
        assertEquals(1_699_999_800_000L, roundTripped.collapsedSinceMs)
    }
}
