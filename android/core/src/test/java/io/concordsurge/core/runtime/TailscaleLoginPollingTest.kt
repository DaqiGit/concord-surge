package io.concordsurge.core.runtime

import io.concordsurge.shared.model.OperationResult
import io.concordsurge.shared.model.TailscaleStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class TailscaleLoginPollingTest {
    @Test
    fun stopsPollingImmediatelyOnceLoginUrlAppears() = runBlocking {
        var fetchCalls = 0
        var sleepCalls = 0
        val result = pollTailscaleLoginResult(
            maxAttempts = 15,
            pollDelayMs = 200L,
            sleep = { sleepCalls++ },
        ) {
            fetchCalls++
            if (fetchCalls == 2) {
                TailscaleStatus(loginUrl = "https://login.tailscale.com/a/test123")
            } else {
                TailscaleStatus()
            }
        }

        assertEquals(
            OperationResult(
                ok = true,
                message = "已获取 Tailscale 登录链接",
                data = "https://login.tailscale.com/a/test123",
            ),
            result,
        )
        assertEquals(2, fetchCalls)
        assertEquals(1, sleepCalls)
    }

    @Test
    fun returnsFailureImmediatelyWhenLoginErrorAppears() = runBlocking {
        var fetchCalls = 0
        var sleepCalls = 0
        val result = pollTailscaleLoginResult(
            maxAttempts = 15,
            pollDelayMs = 200L,
            sleep = { sleepCalls++ },
        ) {
            fetchCalls++
            if (fetchCalls == 2) {
                TailscaleStatus(loginError = "network unreachable")
            } else {
                TailscaleStatus()
            }
        }

        assertEquals(
            OperationResult(
                ok = false,
                message = "获取 Tailscale 登录链接失败：network unreachable",
            ),
            result,
        )
        assertEquals(2, fetchCalls)
        assertEquals(1, sleepCalls)
    }

    @Test
    fun returnsPendingMessageWhenPollingTimesOut() = runBlocking {
        var fetchCalls = 0
        var sleepCalls = 0
        val result = pollTailscaleLoginResult(
            maxAttempts = 15,
            pollDelayMs = 200L,
            sleep = { sleepCalls++ },
        ) {
            fetchCalls++
            TailscaleStatus()
        }

        assertEquals(
            OperationResult(
                ok = true,
                message = "正在获取 Tailscale 登录链接…",
                data = null,
            ),
            result,
        )
        assertEquals(15, fetchCalls)
        assertTrueOrEqual(sleepCalls, 14, 15)
    }

    private fun assertTrueOrEqual(actual: Int, minExpected: Int, maxExpected: Int) {
        org.junit.Assert.assertTrue(
            "Expected sleepCalls in $minExpected..$maxExpected but was $actual",
            actual in minExpected..maxExpected,
        )
    }
}
