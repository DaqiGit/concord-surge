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
}
