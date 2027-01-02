package io.concordsurge.ui.settings

import io.concordsurge.shared.model.ControllerStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ControllerSettingsExportHelperTest {

    @Test
    fun buildRequestExportEndpointUrlNormalizesTrailingSlashAndSupportsIpv6() {
        assertEquals(
            "http://100.90.12.64:19091/api/v1/connections/export",
            buildRequestExportEndpointUrl("http://100.90.12.64:19091"),
        )
        assertEquals(
            "http://100.90.12.64:19091/api/v1/connections/export",
            buildRequestExportEndpointUrl("  http://100.90.12.64:19091/  "),
        )
        assertEquals(
            "http://[fd7a:115c:a1e0::1]:19091/api/v1/connections/export",
            buildRequestExportEndpointUrl("http://[fd7a:115c:a1e0::1]:19091/"),
        )
    }

    @Test
    fun buildCollectorLaunchCommandUsesTokenFileAndNeverEmbedsRawToken() {
        val sampleSecret = "deadbeef0123456789abcdef01234567"
        val cmd = buildCollectorLaunchCommand("http://100.90.12.64:19091/")

        assertTrue(cmd.contains("CONCORD_BASE_URL=\"http://100.90.12.64:19091\""))
        assertTrue(cmd.contains("CONCORD_TOKEN_FILE=\"\$HOME/.config/concord-collector/token\""))
        assertTrue(cmd.contains("CONCORD_WAIT_MS=25000"))
        assertTrue(cmd.contains("./tools/request-collector/termux-start.sh"))
        assertFalse("Command must never pass raw token via CLI flag", cmd.contains("--token "))
        assertFalse("Command must never contain raw secret token", cmd.contains(sampleSecret))
        assertFalse("Command must not embed Bearer header directly", cmd.contains("Bearer "))

        assertTrue(buildCollectorLaunchCommand("http://127.0.0.1:19091", waitMs = -100).contains("CONCORD_WAIT_MS=0"))
        assertTrue(buildCollectorLaunchCommand("http://127.0.0.1:19091", waitMs = 90_000).contains("CONCORD_WAIT_MS=30000"))
    }

    @Test
    fun formatExportLastPollTimeCoversEmptyRelativeAndClockSkew() {
        val now = 1_700_000_100_000L
        assertEquals("尚未采集", formatExportLastPollTime(0L, nowMs = now))
        assertEquals("尚未采集", formatExportLastPollTime(-5L, nowMs = now))
        assertEquals("刚刚", formatExportLastPollTime(now, nowMs = now))
        assertEquals("刚刚", formatExportLastPollTime(now - 4_999L, nowMs = now))
        assertEquals("12 秒前", formatExportLastPollTime(now - 12_000L, nowMs = now))
        assertEquals("5 分钟前", formatExportLastPollTime(now - 5 * 60_000L, nowMs = now))
        assertEquals("3 小时前", formatExportLastPollTime(now - 3 * 3_600_000L, nowMs = now))
        assertEquals("2 天前", formatExportLastPollTime(now - 2 * 86_400_000L, nowMs = now))

        val futureClock = formatExportLastPollTime(now + 60_000L, nowMs = now)
        assertTrue("Expected HH:mm:ss fallback for clock skew, got $futureClock", Regex("\\d{2}:\\d{2}:\\d{2}").matches(futureClock))
    }

    @Test
    fun summarizeRequestExportTelemetryMapsStatusTonesAndMetrics() {
        val now = 1_700_000_100_000L

        // Disabled -> neutral
        val disabled = summarizeRequestExportTelemetry(
            status = ControllerStatus(running = true),
            enabled = false,
            nowMs = now,
        )
        assertEquals("已关闭", disabled.badgeLabel)
        assertEquals(ExportStatusTone.NEUTRAL, disabled.badgeTone)

        // Enabled while controller is stopped -> neutral "已开启"
        val enabledStopped = summarizeRequestExportTelemetry(
            status = ControllerStatus(running = false),
            enabled = true,
            nowMs = now,
        )
        assertEquals("已开启", enabledStopped.badgeLabel)
        assertEquals(ExportStatusTone.NEUTRAL, enabledStopped.badgeTone)
        assertEquals("0 / 4096", enabledStopped.bufferSummary)
        assertEquals(0f, enabledStopped.bufferFraction, 1e-6f)
        assertEquals("#0", enabledStopped.latestSeqText)
        assertEquals("0 条", enabledStopped.totalServedText)
        assertEquals("尚未采集", enabledStopped.lastPollText)
        assertNull(enabledStopped.instanceShortId)

        // Enabled while controller is running without active long-poll waiters -> flow "等待采集"
        val waiting = summarizeRequestExportTelemetry(
            status = ControllerStatus(
                running = true,
                exportInstanceId = "9f1c2b3a-4567-89ab-cdef-0123456789ab",
                exportBufferedCount = 128,
                exportBufferCapacity = 4096,
                exportLatestSeq = 4820L,
                exportTotalServed = 4692L,
                exportLastPollAtMs = now - 15_000L,
                exportActiveWaiters = 0,
            ),
            enabled = true,
            nowMs = now,
        )
        assertEquals("等待采集", waiting.badgeLabel)
        assertEquals(ExportStatusTone.FLOW, waiting.badgeTone)
        assertEquals("128 / 4096", waiting.bufferSummary)
        assertEquals(128f / 4096f, waiting.bufferFraction, 1e-5f)
        assertEquals("#4820", waiting.latestSeqText)
        assertEquals("4692 条", waiting.totalServedText)
        assertEquals("15 秒前", waiting.lastPollText)
        assertEquals("9f1c2b3a", waiting.instanceShortId)

        // Enabled with active long-poll waiter -> healthy "长轮询连接中"
        val activeSingle = summarizeRequestExportTelemetry(
            status = ControllerStatus(
                running = true,
                exportBufferedCount = 5000,
                exportBufferCapacity = 4096,
                exportActiveWaiters = 1,
            ),
            enabled = true,
            nowMs = now,
        )
        assertEquals("长轮询连接中", activeSingle.badgeLabel)
        assertEquals(ExportStatusTone.HEALTHY, activeSingle.badgeTone)
        assertEquals(1f, activeSingle.bufferFraction, 1e-6f)

        val activeMulti = summarizeRequestExportTelemetry(
            status = ControllerStatus(
                running = true,
                exportActiveWaiters = 3,
            ),
            enabled = true,
            nowMs = now,
        )
        assertEquals("长轮询连接中 (3)", activeMulti.badgeLabel)
        assertEquals(ExportStatusTone.HEALTHY, activeMulti.badgeTone)
    }
}
